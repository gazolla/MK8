// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * IdempotencyInterceptor — Platform-level request deduplication and Single-Flight collapsing.
 *
 * Occupies position 0 in the Kernel's interceptor chain, running before capability checks.
 *
 * Idempotency key:
 *   - by default the correlationId (a retry of the same request);
 *   - for capabilities whose plugin.json declares "idempotent": true, the request itself:
 *     "cap:" + sha256(name + "|" + canonical JSON of input) — so equal calls from different
 *     callers (different correlationIds) share one execution. The kernel decides this from
 *     the scanned catalog (system.catalog.entry / ready); agents and the protocol don't change.
 *
 * Behaviour per key:
 * 1. Cache: successful results are kept (5 min, or the capability's idempotentTtlSeconds)
 *    and later invokes are answered at once. Errors are delivered but NOT cached, so a retry
 *    gets a fresh attempt (errors are usually transient).
 * 2. Single-Flight: while a key is in flight, further invokes are not forwarded; they wait
 *    and receive the single downstream outcome.
 * 3. In-Flight Expiry: with no outcome within the in-flight timeout, every waiter receives a
 *    capability.error and the key is released — it never stays "collapsed" forever.
 *
 * Every waiter gets the answer re-stamped with its own correlationId.
 */
class IdempotencyInterceptor implements EventInterceptor {

    // ── Eventos que subscreve ─────────────────────────────────────────────────
    private static final String EVT_INVOKE        = "capability.invoke";
    private static final String EVT_RESULT        = "capability.result";
    private static final String EVT_ERROR         = "capability.error";
    private static final String EVT_CATALOG_ENTRY = "system.catalog.entry";
    private static final String EVT_CATALOG_READY = "system.catalog.ready";
    // ── Evento que publica: a chamada terminou (este interceptor consome a resposta) ─
    private static final String EVT_CALL_ANSWERED = "system.call.answered";
    private static final Set<String> SUBSCRIBED   =
            Set.of(EVT_INVOKE, EVT_RESULT, EVT_ERROR, EVT_CATALOG_ENTRY, EVT_CATALOG_READY);

    // ── Configuração
    private static final long   CACHE_TTL_MS      = 5 * 60_000L;
    private static final long   IN_FLIGHT_TTL_MS  =
            Long.getLong("mk8.idempotency.inFlightSeconds", 600) * 1000;
    private static final int    CORR_ID_LOG_LEN   = 8;
    private static final int    MAX_CACHE         = Math.max(64, Integer.getInteger("mk8.idempotency.maxCache", 2048));
    private static final String SOURCE_KERNEL     = "kernel";
    private static final String KEY_PREFIX        = "cap:";

    /** Sorted keys at every level, so {"a":1,"b":2} and {"b":2,"a":1} give the same key. */
    private static final ObjectMapper CANONICAL = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    /** A caller waiting for the outcome of a key, with the correlationId it expects back. */
    record Waiter(String pluginId, String correlationId) {}

    /** One downstream execution: who waits for it and how long its result stays cached. */
    record Flight(List<Waiter> waiters, long cacheTtlMs) {}

    // key → cached capability.result (bounded LRU)
    private final Map<String, KernelEvent>  cache       = Collections.synchronizedMap(
            new LinkedHashMap<>(128, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, KernelEvent> eldest) {
                    return size() > MAX_CACHE;
                }
            });
    // key → the single downstream execution in progress
    private final Map<String, Flight>       inFlight    = new ConcurrentHashMap<>();
    // correlationId of the forwarded invoke → its key
    private final Map<String, String>       corrIdToKey = new ConcurrentHashMap<>();
    // idempotent capability → cache TTL in ms
    private final CatalogView<Long>         idempotent  = new CatalogView<>();
    private final CatalogView<Boolean>      sensitiveCaps = new CatalogView<>();
    private final CatalogView<Boolean>      sessionScopedCaps = new CatalogView<>();

    private final KernelBus bus;
    private final long      cacheTtlMs;
    private final long      inFlightTtlMs;
    private final Set<String> privatePrefixes;

    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().name("idempotency-cleaner").daemon(true).factory());

    IdempotencyInterceptor(KernelBus bus) {
        this(bus, CACHE_TTL_MS, IN_FLIGHT_TTL_MS);
    }

    /** Explicit TTLs — used by tests to keep timeouts short. */
    IdempotencyInterceptor(KernelBus bus, long cacheTtlMs, long inFlightTtlMs) {
        this.bus             = bus;
        this.cacheTtlMs      = cacheTtlMs;
        this.inFlightTtlMs   = inFlightTtlMs;
        this.privatePrefixes = Kernel.parsePrefixes(System.getProperty("mk8.privatePrefixes", "secret."));
    }

    @Override public Set<String> publishes()  { return Set.of(EVT_CALL_ANSWERED); }
    @Override public Set<String> subscribes() { return SUBSCRIBED; }

    // ── EventInterceptor ──────────────────────────────────────────────────────

    @Override
    public boolean handles(String type) {
        return SUBSCRIBED.contains(type);
    }

    @Override
    public boolean intercept(KernelEvent event, String json) throws Exception {
        return switch (event.type()) {
            case EVT_INVOKE              -> handleInvoke(event);
            case EVT_RESULT, EVT_ERROR   -> handleResult(event);
            case EVT_CATALOG_ENTRY       -> { handleCatalogEntry(event); yield false; }
            case EVT_CATALOG_READY       -> { idempotent.commit(); sensitiveCaps.commit(); sessionScopedCaps.commit(); yield false; }
            default                      -> false;
        };
    }

    // ── Catalog view ──────────────────────────────────────────────────────────

    private void handleCatalogEntry(KernelEvent event) throws Exception {
        JsonNode p = KernelEvent.MAPPER.readTree(event.payload());
        String cap = p.path("capabilityName").asText("");
        if (cap.isEmpty()) return;
        if (p.path("sensitive").asBoolean(false)) sensitiveCaps.stage(cap, Boolean.TRUE);
        if ("session".equalsIgnoreCase(p.path("cacheScope").asText(""))) sessionScopedCaps.stage(cap, Boolean.TRUE);
        if (p.path("idempotent").asBoolean(false))
            idempotent.stage(cap, p.path("idempotentTtlSeconds").asLong(cacheTtlMs / 1000) * 1000);
    }

    private boolean isSensitiveOrPrivate(String capName) {
        if (capName == null || capName.isBlank()) return false;
        if (Boolean.TRUE.equals(sensitiveCaps.get(capName))) return true;
        for (String p : privatePrefixes) {
            if (capName.startsWith(p)) return true;
        }
        return false;
    }

    // ── Invoke handling ───────────────────────────────────────────────────────

    private boolean handleInvoke(KernelEvent event) throws Exception {
        String corrId = event.correlationId();
        if (corrId == null) return false; // can't answer a caller without correlationId

        JsonNode p;
        try { p = KernelEvent.MAPPER.readTree(event.payload()); }
        catch (Exception e) { return false; }     // not JSON: CapabilityInterceptor tells the caller
        String   name  = p.path("name").asText("");
        if (isSensitiveOrPrivate(name)) return false;

        Long     ttl   = idempotent.get(name);
        String   callerScope = Boolean.getBoolean("mk8.idempotency.scopeCaller") && event.source() != null
                ? event.source() + ":" : "";
        String   key   = ttl != null
                ? (Boolean.TRUE.equals(sessionScopedCaps.get(name))
                        ? requestKey(name, p.path("input"), event.sessionId())
                        : requestKey(name, p.path("input")))
                : ("corr:" + callerScope + corrId + ":" + requestKey(name, p.path("input")));
        long     ttlMs = ttl != null ? ttl : cacheTtlMs;
        Waiter   me    = new Waiter(event.source(), corrId);

        // The cache check and the in-flight decision are made atomically inside compute():
        // a result stored between a plain cache check and the in-flight check is still seen.
        boolean[] consumed = {false};
        inFlight.compute(key, (k, flight) -> {
            KernelEvent cached = cache.get(key);
            if (cached != null) {
                log("Cache hit for " + label(key, corrId) + " → " + event.source());
                deliver(cached, List.of(me));
                consumed[0] = true;
                return flight;
            }
            if (flight != null) {
                log("Collapsing duplicate invoke for " + label(key, corrId) + " from " + event.source());
                flight.waiters().add(me);
                consumed[0] = true;
                return flight;
            }
            // First execution: forward it, remember how to find this key from its answer.
            Flight first = new Flight(new CopyOnWriteArrayList<>(List.of(me)), ttlMs);
            corrIdToKey.put(corrId, key);
            scheduler.schedule(() -> expireInFlight(key, first, event), inFlightTtlMs, TimeUnit.MILLISECONDS);
            return first;
        });
        return consumed[0];
    }

    /** No outcome arrived in time: release the key and tell every waiter. */
    private void expireInFlight(String key, Flight flight, KernelEvent origin) {
        if (!inFlight.remove(key, flight)) return; // already answered
        String corrId = origin.correlationId();
        corrIdToKey.remove(corrId, key);
        log("In-flight timeout for " + label(key, corrId) + " → error to " + flight.waiters().size() + " caller(s)");
        publishAnswered(origin);
        try {
            String payload = KernelEvent.MAPPER.writeValueAsString(
                    Map.of("reason", "timeout: no result within " + inFlightTtlMs + "ms"));
            deliver(KernelEvent.withCorrelation(EVT_ERROR, payload, SOURCE_KERNEL, corrId, origin.sessionId()),
                    flight.waiters());
        } catch (Exception ignored) {}
        bus.removePendingRoute(corrId);
    }

    /** Tells who keeps open calls that this one is over: its answer stops here and nobody else sees it. */
    private void publishAnswered(KernelEvent call) {
        try {
            bus.route(KernelEvent.withCorrelation(EVT_CALL_ANSWERED, "{}", SOURCE_KERNEL, call.correlationId(), call.sessionId()));
        } catch (Exception e) {
            System.err.println("[IDEMPOTENCY] could not announce the end of a call: " + e.getMessage());
        }
    }

    // ── Result / Error caching and delivery ──────────────────────────────────

    private boolean handleResult(KernelEvent event) {
        String corrId = event.correlationId();
        if (corrId == null) return false;

        String key = corrIdToKey.remove(corrId);
        if (key == null) return false;                // not tracking this request

        // Taking the flight and caching the result happen in one atomic step, so an invoke
        // for the same key sees either the flight or the cached result — never neither.
        boolean success = EVT_RESULT.equals(event.type());
        Flight[] taken = {null};
        inFlight.computeIfPresent(key, (k, f) -> {
            taken[0] = f;
            if (success) cache.put(key, event);
            return null;
        });
        Flight flight = taken[0];
        if (flight == null) return false;

        if (success) {
            long ttl = flight.cacheTtlMs();
            log("Caching result for " + label(key, corrId) + " for " + ttl / 1000 + "s ("
                    + flight.waiters().size() + " caller(s))");
            scheduler.schedule(() -> { if (cache.remove(key, event)) log("Expired cache entry " + label(key, corrId)); },
                    ttl, TimeUnit.MILLISECONDS);
        }
        publishAnswered(event);          // before the delivery: a caller may ask again with the same correlationId
        deliver(event, flight.waiters());

        // Clean up the return-routing table to prevent memory leak.
        bus.removePendingRoute(corrId);
        return true;
    }

    /** Sends {@code outcome} to each waiter, re-stamped with the correlationId it expects. */
    private void deliver(KernelEvent outcome, List<Waiter> waiters) {
        for (Waiter w : waiters) {
            try {
                bus.sendTo(w.pluginId(), KernelEvent.MAPPER.writeValueAsString(
                        outcome.withCorrelationId(w.correlationId())));
            } catch (Exception e) {
                System.err.println("[IDEMPOTENCY] delivery to " + w.pluginId() + " failed: " + e.getMessage());
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** "cap:" + sha256(name + "|" + canonical JSON of input). */
    static String requestKey(String capability, JsonNode input) {
        return requestKey(capability, input, null);
    }

    static String requestKey(String capability, JsonNode input, String sessionScope) {
        try {
            Object value = input == null || input.isMissingNode() ? null : CANONICAL.treeToValue(input, Object.class);
            String prefix = (sessionScope != null && !sessionScope.isBlank()) ? sessionScope + "|" : "";
            String canonical = prefix + capability + "|" + CANONICAL.writeValueAsString(value);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return KEY_PREFIX + HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("cannot compute idempotency key: " + e.getMessage(), e);
        }
    }

    private static String label(String key, String corrId) {
        return key.startsWith(KEY_PREFIX) ? "key=" + key.substring(0, KEY_PREFIX.length() + CORR_ID_LOG_LEN)
                                          : "corrId=" + shortId(corrId);
    }

    private static String shortId(String corrId) {
        return corrId.length() > CORR_ID_LOG_LEN ? corrId.substring(0, CORR_ID_LOG_LEN) : corrId;
    }

    private static void log(String msg) { System.out.println("[IDEMPOTENCY] " + msg); }
}
