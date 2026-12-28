// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/** Checked-exception-safe handler for built-in capability invocations. */
@FunctionalInterface
interface BuiltInHandler {
    String handle(KernelEvent event) throws Exception;
}

/**
 * CapabilityInterceptor — Live capability registry, routing broker, and auction engine.
 *
 * Occupies position 1 in the Kernel's interceptor chain (executing after idempotency).
 * Maintains a local catalog populated via system.catalog.entry events from PluginInterceptor —
 * zero direct dependency on PluginInterceptor. Communicates via events only:
 *   system.catalog.entry/ready → received, builds localCatalog
 *   system.plugin.spawn/usage  → published, PluginInterceptor handles
 *
 * Every invoke delivered to a provider stays an "open call" until it is answered
 * (capability.result/error here, or system.call.answered from IdempotencyInterceptor, which
 * consumes the answers it tracks). If the provider's connection drops first, the caller gets a
 * capability.error with "outcome": "unknown": the work may or may not have been done.
 */
class CapabilityInterceptor implements EventInterceptor {

    // ── Eventos que publica ───────────────────────────────────────────────────
    private static final String EVT_RESULT          = "capability.result";
    private static final String EVT_ERROR           = "capability.error";
    private static final String EVT_BID_REQUEST     = "capability.bid.request";
    private static final String EVT_QUERY_RESULT    = "capability.query.result";
    private static final String EVT_PLUGIN_SPAWN    = "system.plugin.spawn";
    private static final String EVT_PLUGIN_USAGE    = "system.plugin.usage";

    // ── Eventos que subscreve ─────────────────────────────────────────────────
    private static final String EVT_INVOKE         = "capability.invoke";
    private static final String EVT_REGISTER       = "capability.register";
    private static final String EVT_UNREGISTER     = "capability.unregister";
    private static final String EVT_BID_RESPONSE   = "capability.bid.response";
    private static final String EVT_QUERY          = "capability.query";
    private static final String EVT_CATALOG_ENTRY  = "system.catalog.entry";
    private static final String EVT_CATALOG_READY  = "system.catalog.ready";
    private static final String EVT_PLUGIN_DIED    = "system.plugin.died";
    private static final String EVT_PLUGIN_STOPPED = "system.plugin.stopped";
    private static final String EVT_DISCONNECTED   = "system.plugin.disconnected";
    private static final String EVT_PLUGIN_IDLE    = "system.plugin.idle";
    private static final String EVT_CALL_ANSWERED  = "system.call.answered";

    // ── Internos de roteamento ────────────────────────────────────────────────
    private static final String CAP_PREFIX = "capability.";
    private static final String MSG_PREFIX = "message.";
    private static final String CAP_LIST   = "system.capability.list";

    // JSON field keys — eventos de capability & system.catalog.entry
    private static final String F_NAME             = "name";
    private static final String F_PLUGIN_ID        = "pluginId";
    private static final String F_AGENT_ID         = "agentId";
    private static final String F_TRIGGER          = "triggerEvent";
    private static final String F_BID_WEIGHT       = "bidWeight";
    private static final String F_CAP_NAME         = "capabilityName";
    private static final String F_CORR_ID          = "correlationId";
    private static final String F_SCORE            = "score";
    private static final String F_LOAD             = "load";
    private static final String FC_PLUGIN_DIR      = "pluginDir";
    private static final String FC_ON_DEMAND       = "onDemand";
    private static final String FC_PERSISTENT      = "persistent";
    private static final String FC_IDLE_TIMEOUT    = "idleTimeoutSeconds";
    private static final String FC_LAUNCH_CMD      = "launchCommand";
    private static final String FC_PLUGIN_TYPE     = "pluginType";
    private static final String FC_DESCRIPTION     = "description";
    private static final String FC_INPUT_SCHEMA    = "inputSchema";
    private static final String FC_TAGS            = "tags";
    private static final String FC_INTERNAL        = "internal";
    private static final String FC_IDEMPOTENT      = "idempotent";
    private static final String FC_IDEMPOTENT_TTL  = "idempotentTtlSeconds";


    // Configuração
    private static final long   AUCTION_TIMEOUT_MS = 500;
    private static final long   CATALOG_AWAIT_MS   = 500;
    // How long an invoke waits for an on-demand provider to spawn and register.
    // Generous by default: a first `jbang` run may compile and download dependencies.
    private static final long   ON_DEMAND_TIMEOUT_MS =
            Long.getLong("mk8.onDemandTimeoutSeconds", 120) * 1000;
    // The same limit IdempotencyInterceptor gives an answer: past it, a call no longer counts as open.
    private static final long   IN_FLIGHT_TTL_MS   =
            Long.getLong("mk8.idempotency.inFlightSeconds", 600) * 1000;
    private static final String SOURCE_KERNEL      = "kernel";

    // ── Inner types ───────────────────────────────────────────────────────────

    // contract: what a capability registered at runtime says about itself (type, description,
    // inputSchema, tags, internal) — used only when no scanned plugin.json declares it.
    record Registration(String pluginId, String triggerEvent, double bidWeight, JsonNode contract) {}

    record BidEntry(String agentId, double score, double load) {
        double effective() { return score * (1.0 - load); }
    }

    /** An invoke delivered to a provider and not answered yet. */
    private record OpenCall(String pluginId, KernelEvent invoke, long sinceMs) {}

    private record RegisterPayload(String name, String pluginId, String trigger, double bidWeight, JsonNode contract) {}

    static class AuctionContext {
        final KernelEvent        originalEvent;
        final List<Registration> candidates;
        final List<BidEntry>     bids     = Collections.synchronizedList(new ArrayList<>());
        private final AtomicBoolean resolved = new AtomicBoolean(false);

        AuctionContext(KernelEvent originalEvent, List<Registration> candidates) {
            this.originalEvent = originalEvent;
            this.candidates    = List.copyOf(candidates);
        }

        boolean tryResolve() { return resolved.compareAndSet(false, true); }
        boolean isResolved() { return resolved.get(); }

        Optional<Registration> winner() {
            return bids.stream()
                    .max(Comparator.comparingDouble(BidEntry::effective))
                    .map(BidEntry::agentId)
                    .flatMap(id -> candidates.stream()
                            .filter(r -> r.pluginId().equals(id))
                            .findFirst());
        }
    }

    // ── Fields ────────────────────────────────────────────────────────────────

    private final KernelBus                       bus;
    private final Map<String, BuiltInHandler>     builtins;
    private final Map<String, List<Registration>> registrations  = new ConcurrentHashMap<>();
    private final Map<String, List<KernelEvent>>  pendingInvokes = new ConcurrentHashMap<>();
    private final Map<String, AuctionContext>      auctions       = new ConcurrentHashMap<>();
    // correlationId → the delivered invoke waiting for its answer
    private final Map<String, OpenCall>            openCalls      = new ConcurrentHashMap<>();
    // Scanned catalog: staged on system.catalog.entry, swapped in on system.catalog.ready.
    private final CatalogView<CatalogEntry>        localCatalog   = new CatalogView<>();
    private final CompletableFuture<Void>          catalogReady   = new CompletableFuture<>();
    private final long                             onDemandTimeoutMs;
    private final long                             inFlightTtlMs;

    // ── Construction ──────────────────────────────────────────────────────────

    CapabilityInterceptor(KernelBus bus) {
        this(bus, ON_DEMAND_TIMEOUT_MS);
    }

    /** Explicit on-demand timeout — used by tests to keep it short. */
    CapabilityInterceptor(KernelBus bus, long onDemandTimeoutMs) {
        this(bus, onDemandTimeoutMs, IN_FLIGHT_TTL_MS);
    }

    CapabilityInterceptor(KernelBus bus, long onDemandTimeoutMs, long inFlightTtlMs) {
        this.bus               = bus;
        this.onDemandTimeoutMs = onDemandTimeoutMs;
        this.inFlightTtlMs     = inFlightTtlMs;
        this.builtins          = Map.of(CAP_LIST, e -> buildCapabilityList());
    }

    @Override public Set<String> publishes() {
        return Set.of(EVT_RESULT, EVT_ERROR, EVT_BID_REQUEST,
                      EVT_QUERY_RESULT, EVT_PLUGIN_SPAWN, EVT_PLUGIN_USAGE);
    }

    @Override public Set<String> subscribes() {
        return Set.of(EVT_INVOKE, EVT_REGISTER, EVT_UNREGISTER, EVT_BID_RESPONSE,
                      EVT_QUERY, EVT_CATALOG_ENTRY,
                      EVT_CATALOG_READY, EVT_PLUGIN_DIED, EVT_PLUGIN_STOPPED,
                      EVT_DISCONNECTED, EVT_PLUGIN_IDLE, EVT_CALL_ANSWERED);
    }

    // ── EventInterceptor ──────────────────────────────────────────────────────

    @Override
    public boolean handles(String type) {
        return type.startsWith(CAP_PREFIX)
            || type.equals(EVT_CATALOG_ENTRY)
            || type.equals(EVT_CATALOG_READY)
            || type.equals(EVT_PLUGIN_DIED)
            || type.equals(EVT_PLUGIN_STOPPED)
            || type.equals(EVT_DISCONNECTED)
            || type.equals(EVT_PLUGIN_IDLE)
            || type.equals(EVT_CALL_ANSWERED);
    }

    @Override
    public boolean intercept(KernelEvent event, String json) throws Exception {
        return switch (event.type()) {
            case EVT_INVOKE                            -> { handleInvoke(event);          yield true;  }
            case EVT_RESULT, EVT_ERROR                 -> { handleResult(event, json);    yield true;  }
            case EVT_REGISTER                          -> { handleRegister(event);        yield false; }
            case EVT_UNREGISTER                        -> { handleUnregister(event);      yield true;  }
            case EVT_BID_RESPONSE                      -> { handleBidResponse(event);     yield true;  }
            case EVT_QUERY                             -> { handleQuery(event);           yield true;  }
            case EVT_CATALOG_ENTRY                     -> { handleCatalogEntry(event);    yield false; }
            case EVT_CATALOG_READY                     -> { handleCatalogReady();         yield false; }
            case EVT_PLUGIN_DIED, EVT_PLUGIN_STOPPED   -> { handlePluginDied(event);      yield false; }
            case EVT_DISCONNECTED                      -> { handleDisconnected(event);    yield false; }
            case EVT_PLUGIN_IDLE                       -> { handlePluginIdle(event);      yield true;  }
            case EVT_CALL_ANSWERED                     -> { handleCallAnswered(event);    yield true;  }
            default                                    ->                                       false;
        };
    }

    // ── Catalog local — recebe push do PluginInterceptor ──────────────────────────

    private void handleCatalogEntry(KernelEvent event) throws Exception {
        JsonNode p       = KernelEvent.MAPPER.readTree(event.payload());
        JsonNode cmdNode = p.path(FC_LAUNCH_CMD);
        String[] cmd     = cmdNode.isArray()
                ? StreamSupport.stream(cmdNode.spliterator(), false)
                               .map(JsonNode::asText).toArray(String[]::new)
                : null;
        var entry = new CatalogEntry(
                p.path(F_PLUGIN_ID).asText(),
                p.path(FC_PLUGIN_DIR).asText(),
                p.path(F_CAP_NAME).asText(),
                p.path(F_TRIGGER).asText(null),
                p.path(FC_ON_DEMAND).asBoolean(),
                p.path(FC_PERSISTENT).asBoolean(),
                p.path(F_BID_WEIGHT).asDouble(1.0),
                p.path(FC_IDLE_TIMEOUT).asInt(300),
                cmd,
                p.path(FC_PLUGIN_TYPE).asText(null),
                p.path(FC_DESCRIPTION).asText(""),
                p.hasNonNull(FC_INPUT_SCHEMA) ? p.get(FC_INPUT_SCHEMA) : null,
                StreamSupport.stream(p.path(FC_TAGS).spliterator(), false).map(JsonNode::asText).toList(),
                p.path(FC_INTERNAL).asBoolean(false),
                p.path(FC_IDEMPOTENT_TTL).asInt(0));
        localCatalog.stage(entry.capabilityName(), entry);
    }

    private void handleCatalogReady() {
        localCatalog.commit();
        catalogReady.complete(null);
    }

    // ── Registration ──────────────────────────────────────────────────────────

    private static final List<String> RESERVED_TRIGGER_PREFIXES = List.of(
            "plugin.", "blackboard.", "secret.",
            "capability.register", "capability.unregister", "capability.invoke",
            "capability.result", "capability.error", "capability.bid.", "capability.query");

    private static boolean isAllowedTrigger(String trigger, String source) {
        if (trigger == null) return true;
        if (trigger.startsWith("system.")) {
            return "plugin-lifecycle".equals(source) || "kernel".equals(source);
        }
        for (String p : RESERVED_TRIGGER_PREFIXES) {
            if (trigger.startsWith(p)) return false;
        }
        return true;
    }

    void handleRegister(KernelEvent event) throws Exception {
        RegisterPayload r = parseRegister(event);
        if (r == null) return;
        if (event.source() != null && !r.pluginId().equals(event.source())) {
            System.err.println("[CAP-IDX] Rejected registration spoofing pluginId=" + r.pluginId() + " from source=" + event.source());
            return;
        }
        if (!isAllowedTrigger(r.trigger(), event.source())) {
            System.err.println("[CAP-IDX] Rejected reserved triggerEvent=" + r.trigger() + " from " + r.pluginId());
            return;
        }

        // A plugin that comes back takes its own place: a second entry would send every call to an auction.
        registrations.compute(r.name(), (k, old) -> {
            var list = new CopyOnWriteArrayList<Registration>(old != null ? old : List.of());
            list.removeIf(reg -> reg.pluginId().equals(r.pluginId()));
            list.add(new Registration(r.pluginId(), r.trigger(), r.bidWeight(), r.contract()));
            return list;
        });

        System.out.println("[CAP-IDX] Registered: " + r.name() + " → " + r.pluginId()
                + (r.trigger() != null ? " trigger=" + r.trigger() : " (agent)") + " weight=" + r.bidWeight());

        List<KernelEvent> pending = pendingInvokes.remove(r.name());
        if (pending != null && !pending.isEmpty()) {
            Registration reg = registrations.get(r.name()).get(0);
            System.out.println("[CAP-IDX] Draining " + pending.size() + " queued invoke(s) for: " + r.name());
            for (KernelEvent e : pending) {
                try { routeToProvider(reg, e); } catch (Exception ignored) {}
            }
        }
    }

    void handleUnregister(KernelEvent event) throws Exception {
        RegisterPayload r = parseRegister(event);
        if (r == null) return;
        if (event.source() != null && !r.pluginId().equals(event.source())) {
            System.err.println("[CAP-IDX] Rejected unregister spoofing pluginId=" + r.pluginId() + " from source=" + event.source());
            return;
        }
        registrations.getOrDefault(r.name(), List.of()).removeIf(reg -> reg.pluginId().equals(r.pluginId()));
        System.out.println("[CAP-IDX] Unregistered: " + r.name() + " from " + r.pluginId());
    }

    private RegisterPayload parseRegister(KernelEvent event) throws Exception {
        JsonNode p      = KernelEvent.MAPPER.readTree(event.payload());
        String   name   = p.path(F_NAME).asText(null);
        String   plugin = p.path(F_PLUGIN_ID).asText(null);
        if (name == null || plugin == null) return null;
        String trigger = p.path(F_TRIGGER).asText(null);
        if (trigger != null && trigger.isBlank()) trigger = null;
        return new RegisterPayload(name, plugin, trigger, p.path(F_BID_WEIGHT).asDouble(1.0), p);
    }

    // ── Invoke routing ────────────────────────────────────────────────────────

    void handleInvoke(KernelEvent event) throws Exception {
        String corrId = event.correlationId();
        if (corrId != null && event.source() != null)
            bus.addPendingRoute(corrId, event.source());     // before any refusal: the error needs the way back

        String capName;
        try { capName = parseCapabilityName(event); }
        catch (Exception e) { publishError(event, "malformed invoke: the payload is not JSON"); return; }
        if (capName == null) { publishError(event, "missing capability name"); return; }

        trackUsage(capName);
        if (handleBuiltIn(capName, event)) return;

        List<Registration> providers = registrations.get(capName);
        System.out.println("[CAP-IDX] invoke " + capName + " from=" + event.source()
                + " corrId=" + corrId
                + " providers=" + (providers == null ? 0 : providers.size()));

        if (providers == null || providers.isEmpty()) {
            handleNoProvider(capName, event);
            return;
        }
        if (providers.size() == 1) routeToProvider(providers.get(0), event);
        else                       startAuction(capName, new ArrayList<>(providers), event);
    }

    private String parseCapabilityName(KernelEvent event) throws Exception {
        String name = KernelEvent.MAPPER.readTree(event.payload()).path(F_NAME).asText(null);
        return (name != null && !name.isBlank()) ? name : null;
    }

    private boolean handleBuiltIn(String capName, KernelEvent event) throws Exception {
        BuiltInHandler handler = builtins.get(capName);
        if (handler == null) return false;
        replyResult(event, handler.handle(event));
        return true;
    }

    private void trackUsage(String capName) {
        try {
            String payload = KernelEvent.MAPPER.writeValueAsString(Map.of(F_CAP_NAME, capName));
            bus.route(KernelEvent.of(EVT_PLUGIN_USAGE, payload, SOURCE_KERNEL));
        } catch (Exception ignored) {}
    }

    private void handleNoProvider(String capName, KernelEvent event) throws Exception {
        try { catalogReady.get(CATALOG_AWAIT_MS, TimeUnit.MILLISECONDS); }
        catch (TimeoutException ignored) {}

        CatalogEntry entry = localCatalog.get(capName);
        if (entry == null)                                   { publishError(event, "no provider for: " + capName);
                                                               System.out.println("[CAP-IDX] No provider for: " + capName); return; }
        if (entry.persistent() && entry.triggerEvent() != null) { routePersistent(entry, event); return; }
        if (entry.onDemand())                                { queueOnDemand(capName, event); return; }
        publishError(event, "no live provider for: " + capName);
    }

    private void routePersistent(CatalogEntry entry, KernelEvent event) throws Exception {
        deliver(entry.pluginId(), entry.triggerEvent(), event);
        System.out.println("[CAP-IDX] Catalog route (persistent) → " + entry.triggerEvent());
    }

    private void queueOnDemand(String capName, KernelEvent event) throws Exception {
        pendingInvokes.compute(capName, (k, list) -> {
            var l = list != null ? list : new CopyOnWriteArrayList<KernelEvent>();
            l.add(event);
            return l;
        });
        CompletableFuture.delayedExecutor(onDemandTimeoutMs, TimeUnit.MILLISECONDS)
                .execute(() -> expirePending(capName, event));
        String payload = KernelEvent.MAPPER.writeValueAsString(Map.of(F_CAP_NAME, capName));
        bus.route(KernelEvent.of(EVT_PLUGIN_SPAWN, payload, SOURCE_KERNEL));
        System.out.println("[CAP-IDX] Queued on-demand invoke for: " + capName);
    }

    /** The provider never registered in time — answer the caller instead of leaving it hanging. */
    private void expirePending(String capName, KernelEvent event) {
        boolean[] removed = {false};
        pendingInvokes.computeIfPresent(capName, (k, list) -> {
            removed[0] = list.remove(event);
            return list.isEmpty() ? null : list;
        });
        if (removed[0]) {
            System.out.println("[CAP-IDX] On-demand timeout for: " + capName);
            SystemError.report(bus, capName, "its plugin did not start within " + onDemandTimeoutMs / 1000
                    + " s — see logs/ for the plugin's own log");
            publishError(event, "timeout: provider for " + capName
                    + " did not register within " + onDemandTimeoutMs + "ms");
        }
    }

    /** Fails every queued invoke for capName (e.g. its provider died before registering). */
    private void failPending(String capName, String reason) {
        List<KernelEvent> pending = pendingInvokes.remove(capName);
        if (pending == null) return;
        System.out.println("[CAP-IDX] Failing " + pending.size() + " queued invoke(s) for " + capName + ": " + reason);
        pending.forEach(e -> publishError(e, reason));
    }

    // ── Auction ───────────────────────────────────────────────────────────────

    void startAuction(String capName, List<Registration> providers, KernelEvent invokeEvent) throws Exception {
        String auctionId = UUID.randomUUID().toString();
        auctions.put(auctionId, new AuctionContext(invokeEvent, providers));

        String bidReq = KernelEvent.MAPPER.writeValueAsString(Map.of(F_CAP_NAME, capName, F_CORR_ID, auctionId));
        bus.route(KernelEvent.withCorrelation(EVT_BID_REQUEST, bidReq, SOURCE_KERNEL, auctionId, invokeEvent.sessionId()));

        System.out.println("[CAP-IDX] Auction started for " + capName
                + " (" + providers.size() + " candidates) id=" + auctionId);
        CompletableFuture.delayedExecutor(AUCTION_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .execute(() -> resolveAuction(auctionId));
    }

    void handleBidResponse(KernelEvent event) throws Exception {
        JsonNode p     = KernelEvent.MAPPER.readTree(event.payload());
        String   aucId = p.path(F_CORR_ID).asText(null);
        if (aucId == null) return;

        AuctionContext ctx = auctions.get(aucId);
        if (ctx == null || ctx.isResolved()) return;

        String agentId = p.path(F_AGENT_ID).asText(null);
        if (agentId == null) return;
        if (event.source() != null && !agentId.equals(event.source())) return;
        boolean candidate = ctx.candidates.stream().anyMatch(c -> c.pluginId().equals(agentId));
        if (!candidate) return;
        if (ctx.bids.stream().anyMatch(b -> b.agentId().equals(agentId))) return;

        double rawScore = p.path(F_SCORE).asDouble(1.0);
        double rawLoad  = p.path(F_LOAD).asDouble(0.0);
        double score    = Double.isFinite(rawScore) ? Math.max(0.0, Math.min(1000.0, rawScore)) : 0.0;
        double load     = Double.isFinite(rawLoad)  ? Math.max(0.0, Math.min(1.0, rawLoad))    : 1.0;
        ctx.bids.add(new BidEntry(agentId, score, load));

        System.out.println("[CAP-IDX] Bid from " + agentId + " score=" + score
                + " load=" + load + " effective=" + String.format("%.3f", score * (1.0 - load)));

        if (ctx.bids.size() >= ctx.candidates.size()) resolveAuction(aucId);
    }

    void resolveAuction(String auctionId) {
        AuctionContext ctx = auctions.remove(auctionId);
        if (ctx == null || !ctx.tryResolve()) return;

        Registration winner = ctx.winner().orElseGet(() -> ctx.candidates.get(0));
        try {
            routeToProvider(winner, ctx.originalEvent);
            System.out.println("[CAP-IDX] Auction resolved → " + winner.pluginId());
        } catch (Exception e) {
            publishError(ctx.originalEvent, "routing failed: " + e.getMessage());
        }
    }

    // ── Result / Error return routing ─────────────────────────────────────────

    void handleResult(KernelEvent event, String json) {
        String corrId = event.correlationId();
        if (corrId == null) return;
        openCalls.remove(corrId);
        String targetPluginId = bus.removePendingRoute(corrId);
        if (targetPluginId != null) {
            System.out.println("[CAP-IDX] route " + event.type() + " corrId=" + corrId + " → " + targetPluginId);
            bus.sendTo(targetPluginId, json);
        } else {
            System.out.println("[CAP-IDX] No pending route for " + event.type() + " corrId=" + corrId);
        }
    }

    // ── Routing helpers ───────────────────────────────────────────────────────

    void routeToProvider(Registration reg, KernelEvent invokeEvent) throws Exception {
        String type = reg.triggerEvent() != null ? reg.triggerEvent() : MSG_PREFIX + reg.pluginId();
        deliver(reg.pluginId(), type, invokeEvent);
        System.out.println("[CAP-IDX] Route → " + type);
    }

    /** Hands the invoke to its provider and keeps it as an open call until the answer. */
    private void deliver(String pluginId, String type, KernelEvent invoke) throws Exception {
        if (invoke.correlationId() != null) {
            openCalls.values().removeIf(this::expired);
            openCalls.put(invoke.correlationId(), new OpenCall(pluginId, invoke, System.currentTimeMillis()));
        }
        bus.route(forwardAs(invoke, type));
    }

    private boolean expired(OpenCall c) { return System.currentTimeMillis() - c.sinceMs() > inFlightTtlMs; }

    /** The invoke as delivered to its provider: same payload and correlation, the caller kept as source. */
    private KernelEvent forwardAs(KernelEvent origin, String type) {
        return KernelEvent.reply(origin, type, origin.payload(),
                origin.source() != null ? origin.source() : SOURCE_KERNEL);
    }

    // ── system.capability.list ────────────────────────────────────────────────

    String buildCapabilityList() throws Exception {
        try { catalogReady.get(CATALOG_AWAIT_MS, TimeUnit.MILLISECONDS); }
        catch (TimeoutException ignored) {}

        var live = registrations.entrySet().stream()
                .flatMap(e -> e.getValue().stream()
                        .map(r -> capEntryMap(e.getKey(), r.pluginId(), r.bidWeight(), true, r.contract())));

        // A stopped plugin leaves an empty list behind: its capabilities are offline again, not gone.
        var liveNames = registrations.entrySet().stream()
                .filter(e -> !e.getValue().isEmpty()).map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toSet());
        var offline = localCatalog.values().stream()
                .filter(e -> !liveNames.contains(e.capabilityName()))
                .map(e -> {
                    var m = capEntryMap(e.capabilityName(), e.pluginId(), e.bidWeight(), false, null);
                    if (e.onDemand())             m.put("onDemand",  true);
                    if (e.triggerEvent() != null) m.put(F_TRIGGER,   e.triggerEvent());
                    return m;
                });

        return KernelEvent.MAPPER.writeValueAsString(Stream.concat(live, offline).toList());
    }

    /**
     * One list item. The capability's public contract comes from the scanned catalog when known;
     * a capability no plugin.json declares (registered at runtime, e.g. bridged from an external
     * tool server) is described by its own registration.
     */
    private Map<String, Object> capEntryMap(String capability, String provider, double weight, boolean live,
                                            JsonNode contract) {
        var m = new LinkedHashMap<String, Object>();
        m.put("capability", capability);
        m.put("provider",   provider);
        m.put(F_BID_WEIGHT, weight);
        m.put("live",       live);
        CatalogEntry meta = localCatalog.get(capability);
        if (meta != null) {
            if (meta.pluginType() != null)  m.put("type",        meta.pluginType());
            m.put(FC_DESCRIPTION, meta.description());
            if (meta.inputSchema() != null) m.put(FC_INPUT_SCHEMA, meta.inputSchema());
            if (!meta.tags().isEmpty())     m.put(FC_TAGS,        meta.tags());
            if (meta.internal())            m.put(FC_INTERNAL,    true);
            if (meta.idempotent())          m.put(FC_IDEMPOTENT,  true);
        } else if (contract != null) {
            String type = contract.path("type").asText("");
            if (!type.isBlank())                       m.put("type",          type);
            m.put(FC_DESCRIPTION, contract.path(FC_DESCRIPTION).asText(""));
            if (contract.path(FC_INPUT_SCHEMA).isObject()) m.put(FC_INPUT_SCHEMA, contract.get(FC_INPUT_SCHEMA));
            if (contract.path(FC_TAGS).isArray() && !contract.path(FC_TAGS).isEmpty()) m.put(FC_TAGS, contract.get(FC_TAGS));
            if (contract.path(FC_INTERNAL).asBoolean(false)) m.put(FC_INTERNAL, true);
        }
        return m;
    }

    // ── Plugin died/stopped ───────────────────────────────────────────────────

    /**
     * The kernel lost the plugin's connection: nothing sent to it will be answered any more. The
     * connection is read in order, so an answer given just before leaving was already delivered.
     */
    private void handleDisconnected(KernelEvent event) throws Exception {
        if (!SOURCE_KERNEL.equals(event.source())) return;       // only the kernel knows its connections
        String pluginId = KernelEvent.MAPPER.readTree(event.payload()).path("id").asText("");
        if (pluginId.isBlank()) return;
        removeRegistrations(pluginId);
        openCalls.forEach((corrId, call) -> {
            if (!call.pluginId().equals(pluginId) || !openCalls.remove(corrId, call)) return;
            System.out.println("[CAP-IDX] " + pluginId + " left with an open call corrId=" + corrId + " → error to the caller");
            publishError(call.invoke(), Map.of("outcome", "unknown", "reason", "provider " + pluginId
                    + " disconnected before answering: the work may or may not have been done"));
        });
    }

    /** PluginInterceptor is about to stop an idle plugin: say it is in use while it has an open call. */
    private void handlePluginIdle(KernelEvent event) throws Exception {
        String pluginId = KernelEvent.MAPPER.readTree(event.payload()).path(F_PLUGIN_ID).asText("");
        openCalls.values().removeIf(this::expired);
        if (openCalls.values().stream().noneMatch(c -> c.pluginId().equals(pluginId))) return;
        bus.route(KernelEvent.of(EVT_PLUGIN_USAGE,
                KernelEvent.MAPPER.writeValueAsString(Map.of(F_PLUGIN_ID, pluginId)), SOURCE_KERNEL));
    }

    /** IdempotencyInterceptor answered the callers itself (or gave up waiting). */
    private void handleCallAnswered(KernelEvent event) {
        if (SOURCE_KERNEL.equals(event.source()) && event.correlationId() != null)
            openCalls.remove(event.correlationId());
    }

    private void removeRegistrations(String pluginId) {
        boolean removed = registrations.values().stream()
                .mapToInt(list -> { int b = list.size(); list.removeIf(r -> r.pluginId().equals(pluginId)); return b - list.size(); })
                .sum() > 0;
        if (removed)
            System.out.println("[CAP-IDX] Cleaned registrations for dead plugin: " + pluginId);
    }

    void handlePluginDied(KernelEvent event) throws Exception {
        JsonNode p        = KernelEvent.MAPPER.readTree(event.payload());
        String   pluginId = p.path(F_PLUGIN_ID).asText(p.path(F_AGENT_ID).asText(null));
        if (pluginId == null || pluginId.isBlank()) return;
        removeRegistrations(pluginId);

        // Invokes still queued for a capability this plugin was spawned to serve will never be answered.
        String reason = "provider " + pluginId + " exited before registering"
                + (p.hasNonNull("reason") ? " (" + p.path("reason").asText() + ")" : "");
        localCatalog.values().stream()
                .filter(e -> e.pluginId().equals(pluginId))
                .filter(e -> registrations.getOrDefault(e.capabilityName(), List.of()).isEmpty())
                .forEach(e -> failPending(e.capabilityName(), reason));
    }

    // ── capability.query ──────────────────────────────────────────────────────

    void handleQuery(KernelEvent event) throws Exception {
        String             capName = event.payload();
        List<Registration> ps      = registrations.getOrDefault(capName, List.of());
        List<String>       ids     = ps.stream().map(Registration::pluginId).toList();
        String result = KernelEvent.MAPPER.writeValueAsString(Map.of("capability", capName, "providers", ids));
        bus.route(KernelEvent.reply(event, EVT_QUERY_RESULT, result, SOURCE_KERNEL));
    }

    // ── Reply / Error helpers ─────────────────────────────────────────────────

    private void replyResult(KernelEvent event, String resultJson) throws Exception {
        String payload = KernelEvent.MAPPER.writeValueAsString(Map.of("result", resultJson));
        bus.route(KernelEvent.withCorrelation(EVT_RESULT, payload,
                SOURCE_KERNEL, event.correlationId(), event.sessionId()));
    }

    void publishError(KernelEvent origin, String reason) { publishError(origin, Map.of("reason", reason)); }

    private void publishError(KernelEvent origin, Map<String, String> error) {
        try {
            String payload = KernelEvent.MAPPER.writeValueAsString(error);
            bus.route(KernelEvent.withCorrelation(EVT_ERROR, payload,
                    SOURCE_KERNEL, origin.correlationId(), origin.sessionId()));
        } catch (Exception e) {
            System.err.println("[CAP-IDX] Failed to publish error for corrId="
                    + origin.correlationId() + ": " + e.getMessage());
        }
    }
}
