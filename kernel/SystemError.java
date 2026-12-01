// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SystemError — the one way a problem nobody resolved leaves the kernel: the broadcast event
 * {@code system.error {source, message}}. Whoever can act subscribes — a channel shows it to the
 * owner, a supervisor hands it to an agent. The kernel knows none of them.
 *
 * Reported here: every {@code log.error} (the rule for plugins: ERROR = not resolved, the owner
 * must know; WARN = handled, or already told to whoever asked), a plugin that keeps crashing or
 * dies unexpectedly, and an on-demand plugin that never comes up. The same source+message is
 * reported once per {@link #DEDUP_MS}, so a failing loop cannot flood the owner.
 */
final class SystemError {

    static final String TYPE     = "system.error";
    static final long   DEDUP_MS = 10 * 60_000;
    private static final Map<String, Long> lastReported = new ConcurrentHashMap<>();
    /** A log line's own prefix ("[TELEGRAM] ERROR: "), which the event's source already says. */
    private static final java.util.regex.Pattern LINE_PREFIX = java.util.regex.Pattern.compile("^\\[[^\\]]*\\]\\s*(ERROR:\\s*)?");

    private SystemError() {}

    static void report(KernelBus bus, String source, String message) {
        if (message == null) return;
        message = LINE_PREFIX.matcher(message.strip()).replaceFirst("");
        if (message.isBlank()) return;
        long now = System.currentTimeMillis();
        String key = source + "|" + message;
        Long prev = lastReported.get(key);
        if (prev != null && now - prev < DEDUP_MS) return;
        if (lastReported.size() > 1_000) lastReported.clear();
        lastReported.put(key, now);
        try {
            bus.route(KernelEvent.of(TYPE, KernelEvent.MAPPER.writeValueAsString(
                    Map.of("source", source == null ? "?" : source, "message", message.strip())), "kernel"));
        } catch (Exception ignored) {
            // reporting must never break routing
        }
    }
}
