// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import java.util.*;
import java.util.concurrent.*;

/**
 * IdempotencyInterceptor — Platform-level request deduplication and Single-Flight collapsing.
 *
 * Occupies position 0 in the Kernel's interceptor chain, running before capability checks.
 * It eliminates redundant computation by implementing two caching and routing strategies:
 * 1. Sliding-Window Cache: Stores successful results for 5 minutes. Subsequent invokes
 *    with the same correlationId are answered instantly from cache without routing.
 *    Errors are delivered to every waiting caller but NOT cached, so a retry with the
 *    same correlationId gets a fresh attempt (errors are usually transient).
 * 2. Single-Flight Collapsing: If identical invokes arrive concurrently, only the first
 *    is forwarded downstream. Duplicate callers are registered in-flight and then
 *    answered simultaneously once the single downstream outcome is received.
 * 3. In-Flight Expiry: if no outcome arrives within the in-flight timeout (provider
 *    crashed, message lost), every waiting caller receives a capability.error and the
 *    correlationId is released — it never stays "collapsed" forever.
 *
 * The idempotency key is the correlationId alone (payload is not hashed): callers
 * must use a fresh correlationId for every logically distinct request.
 *
 * Employs atomic compute blocks on concurrent maps to prevent race conditions during
 * simultaneous cache checks and result deliveries. Interceptor return values are used
 * to consume events completely and avoid broadcast noise when cache hits occur.
 */
class IdempotencyInterceptor implements EventInterceptor {

    // ── Eventos que subscreve ─────────────────────────────────────────────────
    private static final String EVT_INVOKE = "capability.invoke";
    private static final String EVT_RESULT = "capability.result";
    private static final String EVT_ERROR  = "capability.error";

    // ── Configuração
    private static final long   CACHE_TTL_MS      = 5 * 60_000L;
    private static final long   IN_FLIGHT_TTL_MS  =
            Long.getLong("mk8.idempotency.inFlightSeconds", 600) * 1000;
    private static final int    CORR_ID_LOG_LEN   = 8;
    private static final String SOURCE_KERNEL     = "kernel";

    // correlationId → cached result/error KernelEvent
    private final Map<String, KernelEvent>        cache    = new ConcurrentHashMap<>();

    // correlationId → list of pluginIds waiting for the result
    private final Map<String, List<String>> inFlight = new ConcurrentHashMap<>();

    private final KernelBus bus;
    private final long      cacheTtlMs;
    private final long      inFlightTtlMs;

    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().name("idempotency-cleaner").daemon(true).factory());

    IdempotencyInterceptor(KernelBus bus) {
        this(bus, CACHE_TTL_MS, IN_FLIGHT_TTL_MS);
    }

    /** Explicit TTLs — used by tests to keep timeouts short. */
    IdempotencyInterceptor(KernelBus bus, long cacheTtlMs, long inFlightTtlMs) {
        this.bus           = bus;
        this.cacheTtlMs    = cacheTtlMs;
        this.inFlightTtlMs = inFlightTtlMs;
    }

    @Override public Set<String> publishes()  { return Set.of(); }
    @Override public Set<String> subscribes() { return Set.of(EVT_INVOKE, EVT_RESULT, EVT_ERROR); }

    // ── EventInterceptor ──────────────────────────────────────────────────────

    @Override
    public boolean handles(String type) {
        return type.equals(EVT_INVOKE)
            || type.equals(EVT_RESULT)
            || type.equals(EVT_ERROR);
    }

    @Override
    public boolean intercept(KernelEvent event, String json) throws Exception {
        return switch (event.type()) {
            case EVT_INVOKE              -> handleInvoke(event, json);
            case EVT_RESULT, EVT_ERROR   -> handleResult(event, json);
            default                      -> false;
        };
    }

    // ── Invoke handling ───────────────────────────────────────────────────────

    private boolean handleInvoke(KernelEvent event, String json) throws Exception {
        String corrId = event.correlationId();
        if (corrId == null) return false; // can't enforce idempotency without correlationId

        // Case 1: Return cached result instantly (checked before acquiring inFlight lock)
        KernelEvent cached = cache.get(corrId);
        if (cached != null) {
            System.out.println("[IDEMPOTENCY] Cache hit for corrId=" + shortId(corrId)
                    + " → returning cached result to " + event.source());
            bus.sendTo(event.source(), KernelEvent.MAPPER.writeValueAsString(cached));
            return true;
        }

        // Cases 2 & 3 are decided atomically via compute() on the inFlight map.
        // This closes the race window between the cache miss above and the inFlight check:
        // if handleResult() runs between those two points, inFlight will be empty but cache
        // will be populated — the re-check inside compute() catches that and returns the
        // cached result instead of registering a new in-flight entry.
        boolean[] consumed = {false};
        inFlight.compute(corrId, (k, callers) -> {
            // Re-check cache inside the atomic compute block
            KernelEvent recheck = cache.get(corrId);
            if (recheck != null) {
                System.out.println("[IDEMPOTENCY] Cache hit (recheck) for corrId=" + shortId(corrId)
                        + " → returning cached result to " + event.source());
                try { bus.sendTo(event.source(), KernelEvent.MAPPER.writeValueAsString(recheck)); }
                catch (Exception ignored) {}
                consumed[0] = true;
                return null; // do not create an inFlight entry
            }

            if (callers != null) {
                // Case 2: already in-flight — collapse
                System.out.println("[IDEMPOTENCY] Collapsing duplicate invoke for corrId=" + shortId(corrId)
                        + " from " + event.source());
                callers.add(event.source());
                consumed[0] = true;
                return callers;
            }

            // Case 3: first execution — register in-flight, with an expiry guard
            List<String> first = new CopyOnWriteArrayList<>();
            first.add(event.source());
            scheduler.schedule(() -> expireInFlight(event, first), inFlightTtlMs, TimeUnit.MILLISECONDS);
            return first;
        });
        return consumed[0];
    }

    /** No outcome arrived in time: release the corrId and tell every waiting caller. */
    private void expireInFlight(KernelEvent origin, List<String> callers) {
        String corrId = origin.correlationId();
        if (!inFlight.remove(corrId, callers)) return; // already answered
        System.out.println("[IDEMPOTENCY] In-flight timeout for corrId=" + shortId(corrId)
                + " → error to " + callers.size() + " caller(s)");
        try {
            String payload = KernelEvent.MAPPER.writeValueAsString(
                    Map.of("reason", "timeout: no result within " + inFlightTtlMs + "ms"));
            String json = KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation(
                    EVT_ERROR, payload, SOURCE_KERNEL, corrId, origin.sessionId()));
            callers.forEach(c -> bus.sendTo(c, json));
        } catch (Exception ignored) {}
        bus.removePendingRoute(corrId);
    }

    // ── Result / Error caching and delivery ──────────────────────────────────

    private boolean handleResult(KernelEvent event, String json) throws Exception {
        String corrId = event.correlationId();
        if (corrId == null) return false;

        List<String> callers = inFlight.remove(corrId);
        if (callers == null) return false; // not tracking this corrId

        if (EVT_RESULT.equals(event.type())) {
            cache.put(corrId, event);
            System.out.println("[IDEMPOTENCY] Caching result for corrId=" + shortId(corrId)
                    + " (" + callers.size() + " caller(s))");
            scheduler.schedule(() -> {
                if (cache.remove(corrId, event))
                    System.out.println("[IDEMPOTENCY] Expired cache entry for corrId=" + shortId(corrId));
            }, cacheTtlMs, TimeUnit.MILLISECONDS);
        }

        for (String callerId : callers) {
            System.out.println("[IDEMPOTENCY] Delivering result to caller: " + callerId);
            bus.sendTo(callerId, json);
        }

        // Clean up the return-routing table to prevent memory leak.
        bus.removePendingRoute(corrId);
        return true;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String shortId(String corrId) {
        return corrId.length() > CORR_ID_LOG_LEN ? corrId.substring(0, CORR_ID_LOG_LEN) : corrId;
    }
}
