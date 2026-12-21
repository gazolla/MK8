// Shared file — compiled with the kernel when launched (jbang --sources=..., see launcher/Boot.java). No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * AuditInterceptor — Lossless, structured local audit trail (OSS / Apache 2.0).
 *
 * Pure observer: inspects every event traversing the Kernel bus without ever consuming or
 * mutating it ({@link #intercept} always returns {@code false}). Writes one JSON object per line
 * (JSONL) to {@code <logs>/audit.jsonl} (or {@code MK8_AUDIT_FILE} env override).
 *
 * Guarantees:
 *   - Lossless: uses a blocking queue (backpressure, never silent drop) and flushes remaining
 *     events on JVM shutdown.
 *   - Secret-safe: payloads of private-prefix events (default {@code secret.*}) are replaced by
 *     {@code {"redacted":true}}, and sensitive keys ({@code secret}, {@code password}, {@code token},
 *     {@code apiKey}, {@code authorization}, {@code privateKey}) are masked to {@code "[REDACTED]"}.
 *
 * Opt-in: active only when supplied via {@code MK8_EXTRA_SOURCES} / {@code MK8_EXTRA_INTERCEPTORS}
 * or declarative {@code kernel.json} / {@code app.json}.
 */
class AuditInterceptor implements EventInterceptor, InterceptorLifecycle {

    private static final int QUEUE_CAPACITY = 16_384;
    private static final String[] SENSITIVE_KEYS = {
        "secret", "password", "passwd", "token", "apikey", "api_key", "authorization", "privatekey", "private_key"
    };

    private final Path auditFile;
    private final Set<String> privatePrefixes;
    private final BlockingQueue<String> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private volatile boolean running = true;
    private Thread writerThread;

    AuditInterceptor(KernelBus bus, KernelConfig config) {
        String envFile = System.getenv("MK8_AUDIT_FILE");
        if (envFile != null && !envFile.isBlank()) {
            this.auditFile = Path.of(envFile.strip());
        } else {
            Path dir = (config != null && config.logsOverride() != null)
                    ? config.logsOverride()
                    : (config != null && config.scanRoot() != null ? config.scanRoot().resolve("logs") : Path.of("logs"));
            this.auditFile = dir.resolve("audit.jsonl");
        }
        this.privatePrefixes = Kernel.parsePrefixes(System.getProperty("mk8.privatePrefixes", "secret."));
    }

    @Override
    public void onStart() {
        try { Files.createDirectories(auditFile.toAbsolutePath().getParent()); } catch (IOException ignored) {}
        writerThread = Thread.ofPlatform().name("audit-writer").daemon(false).start(this::drain);
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdownAndFlush, "audit-shutdown"));
        System.out.println("[AUDIT-INTERCEPTOR] recording lossless JSONL to " + auditFile);
    }

    @Override
    public boolean handles(String type) { return true; }

    @Override
    public boolean intercept(KernelEvent event, String json) {
        if (event == null) return false;
        try {
            String line = formatRecord(event);
            queue.put(line); // lossless: apply backpressure instead of silently dropping
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("[AUDIT-INTERCEPTOR] format error: " + e.getMessage());
        }
        return false; // pure observer — never consumes events
    }

    String formatRecord(KernelEvent event) throws Exception {
        ObjectNode rec = KernelEvent.MAPPER.createObjectNode();
        rec.put("ts", Instant.now().toString());
        rec.put("id", event.id());
        rec.put("type", event.type());
        rec.put("source", event.source());
        if (event.correlationId() != null) rec.put("correlationId", event.correlationId());
        if (event.sessionId() != null)     rec.put("sessionId", event.sessionId());
        if (event.traceId() != null)       rec.put("traceId", event.traceId());

        if (isPrivateType(event.type())) {
            ObjectNode redacted = KernelEvent.MAPPER.createObjectNode();
            redacted.put("redacted", true);
            rec.set("payload", redacted);
        } else if (event.payload() != null && !event.payload().isBlank()) {
            try {
                JsonNode parsed = KernelEvent.MAPPER.readTree(event.payload());
                rec.set("payload", redactNode(parsed));
            } catch (Exception ignored) {
                rec.put("payload", event.payload());
            }
        }
        return KernelEvent.MAPPER.writeValueAsString(rec);
    }

    private boolean isPrivateType(String type) {
        if (type == null) return false;
        for (String p : privatePrefixes) {
            if (type.startsWith(p)) return true;
        }
        return false;
    }

    static JsonNode redactNode(JsonNode node) {
        if (node == null) return null;
        if (node.isObject()) {
            ObjectNode copy = KernelEvent.MAPPER.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                if (isSensitiveKey(e.getKey())) {
                    copy.put(e.getKey(), "[REDACTED]");
                } else {
                    copy.set(e.getKey(), redactNode(e.getValue()));
                }
            }
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = KernelEvent.MAPPER.createArrayNode();
            for (JsonNode item : node) copy.add(redactNode(item));
            return copy;
        }
        return node;
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.endsWith("tokens")) return false; // LLM token counters (inputTokens, outputTokens, totalTokens, maxTokens)
        for (String k : SENSITIVE_KEYS) {
            if (lower.contains(k)) return true;
        }
        return false;
    }

    void shutdownAndFlush() {
        running = false;
        if (writerThread != null) {
            try { writerThread.join(5_000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
    }

    private void drain() {
        try (BufferedWriter w = Files.newBufferedWriter(auditFile, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            while (running || !queue.isEmpty()) {
                String line = queue.poll(200, TimeUnit.MILLISECONDS);
                if (line != null) {
                    w.write(line);
                    w.newLine();
                    w.flush();
                }
            }
        } catch (Exception e) {
            System.err.println("[AUDIT-INTERCEPTOR] writer stopped: " + e.getMessage());
        }
    }
}
