// Shared file — compiled with the kernel when launched (jbang -s, see launcher/Boot.java). No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;

/**
 * AccessInterceptor — who may call a capability from a conversation (zero domain coupling).
 *
 * Opt-in: active only when named in the Kernel's interceptor args, and inert until a plugin offers
 * a policy. It knows no person, family, channel or session format; only these generic contracts:
 *
 *   capability   "guarded": true   (plugin.json) — called with a sessionId, it goes on only if the
 *                                   policy lets that session call guarded capabilities.
 *   plugin       "accessPolicy": true (plugin.json, top level) — the one plugin whose access.policy
 *                                   events are believed. Two such plugins: neither is believed.
 *   event        access.policy {version, principals: [{id, guarded, sessions: [prefix…]}],
 *                               unknownSessions: "deny-guarded" | "allow"}
 *                a session belongs to a principal when it equals one of its prefixes or starts with
 *                it followed by "-" ("tg-77" covers "tg-77-1a2b3c4d").
 *
 * Decisions, checked in memory on every capability.invoke (no call to anyone):
 *   - not guarded, or no sessionId (a plugin, a routine)            → goes on (as always)
 *   - no policy provider installed                                   → goes on (as always)
 *   - a provider installed but no policy believed yet (or two)       → refused (fail-closed)
 *   - the session's principal has guarded:true                       → goes on
 *   - a principal without it, or no principal and not "allow"         → refused (capability.error)
 *
 * The provider's policy event goes on to whoever subscribes (channels, context); one from any other
 * plugin is dropped here, so a subscriber may trust every access.policy it receives.
 */
class AccessInterceptor implements EventInterceptor, InterceptorLifecycle {

    static final String EVT_INVOKE = "capability.invoke";
    static final String EVT_ERROR  = "capability.error";
    static final String EVT_POLICY = "access.policy";
    static final String EVT_READY  = "system.catalog.ready";
    static final String EVT_SYSERR = "system.error";

    record Principal(String id, boolean guarded, List<String> sessions) {}
    record Policy(List<Principal> principals, boolean allowUnknown) {}

    private final KernelBus bus;
    private final Path scanRoot;
    private final Set<String> scanExclude;
    private volatile Set<String> guarded   = Set.of();
    private volatile Set<String> providers = Set.of();
    private volatile Policy policy = null;

    AccessInterceptor(KernelBus bus, KernelConfig config) {
        this.bus         = bus;
        this.scanRoot    = config != null ? config.scanRoot() : null;
        this.scanExclude = config != null ? config.scanExclude() : Set.of();
    }

    @Override public void onStart() { reloadFromDisk(); }

    @Override public Set<String> publishes()  { return Set.of(EVT_ERROR, EVT_SYSERR); }
    @Override public Set<String> subscribes() { return Set.of(EVT_INVOKE, EVT_POLICY, EVT_READY); }

    @Override
    public boolean handles(String type) {
        return EVT_INVOKE.equals(type) || EVT_POLICY.equals(type) || EVT_READY.equals(type);
    }

    @Override
    public boolean intercept(KernelEvent event, String json) {
        return switch (event.type()) {
            case EVT_READY  -> { reloadFromDisk(); yield false; }
            case EVT_POLICY -> !believe(event);
            case EVT_INVOKE -> enforce(event);
            default         -> false;
        };
    }

    // ── What is guarded, and who may tell the policy (from the manifests) ─────

    void reloadFromDisk() {
        if (scanRoot == null || !Files.isDirectory(scanRoot)) return;
        Set<String> caps = new HashSet<>(), prov = new TreeSet<>();
        try {
            for (Path file : PluginScanner.findPluginFiles(scanRoot, scanExclude)) {
                try {
                    JsonNode m = KernelEvent.MAPPER.readTree(file.toFile());
                    String id = m.path("id").asText("");
                    if (id.isBlank()) continue;
                    if (m.path("accessPolicy").asBoolean(false)) prov.add(id);
                    for (JsonNode c : m.path("capabilities"))
                        if (c.path("guarded").asBoolean(false) && !c.path("name").asText("").isBlank()) caps.add(c.path("name").asText());
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        configure(caps, prov);
    }

    /** What is guarded and which plugins offer a policy (tests call it directly). */
    void configure(Set<String> guardedCaps, Set<String> policyProviders) {
        boolean wasOk = providers.size() <= 1;
        guarded = Set.copyOf(guardedCaps);
        providers = Set.copyOf(policyProviders);
        if (providers.size() > 1 && wasOk)
            report("two access policy providers installed " + new TreeSet<>(providers)
                    + ": neither is believed, guarded capabilities are refused in conversations until one is removed");
        if (!providers.isEmpty() && policy != null && providers.size() > 1) policy = null;
    }

    // ── The policy ────────────────────────────────────────────────────────────

    /** True when the event came from the provider (and goes on); false: dropped. */
    boolean believe(KernelEvent event) {
        String from = owner(event.source());
        if (providers.size() != 1 || !providers.contains(from)) {
            System.err.println("[ACCESS] dropped access.policy from " + from + " (provider: " + providers + ")");
            return false;
        }
        try {
            JsonNode p = KernelEvent.MAPPER.readTree(event.payload());
            List<Principal> list = new ArrayList<>();
            for (JsonNode n : p.path("principals")) {
                List<String> s = new ArrayList<>();
                n.path("sessions").forEach(x -> { if (!x.asText("").isBlank()) s.add(x.asText()); });
                list.add(new Principal(n.path("id").asText(""), n.path("guarded").asBoolean(false), List.copyOf(s)));
            }
            policy = new Policy(List.copyOf(list), "allow".equals(p.path("unknownSessions").asText("")));
        } catch (Exception e) {
            System.err.println("[ACCESS] unreadable access.policy from " + from + ": " + e.getMessage());
            return false;
        }
        return true;
    }

    // ── The check ─────────────────────────────────────────────────────────────

    boolean enforce(KernelEvent event) {
        String session = event.sessionId();
        if (session == null || session.isBlank()) return false;
        String cap;
        try { cap = KernelEvent.MAPPER.readTree(event.payload()).path("name").asText(""); }
        catch (Exception e) { return false; }
        if (!guarded.contains(cap)) return false;
        String denied = denial(cap, session);
        if (denied == null) return false;
        System.err.println("[ACCESS] Blocked " + cap + " in session " + session + ": " + denied);
        refuse(event, denied);
        return true;
    }

    /** Null when the session may call this guarded capability; else why not. */
    String denial(String cap, String session) {
        if (providers.isEmpty()) return null;
        Policy p = policy;
        if (p == null || providers.size() > 1) return cap + " is guarded and the access policy is not loaded";
        Principal who = principalOf(p, session);
        if (who == null) return p.allowUnknown() ? null : cap + " is guarded: this conversation belongs to nobody the policy knows";
        return who.guarded() ? null : cap + " is guarded: '" + who.id() + "' may not call it";
    }

    static Principal principalOf(Policy p, String session) {
        for (Principal pr : p.principals())
            for (String s : pr.sessions())
                if (session.equals(s) || session.startsWith(s + "-")) return pr;
        return null;
    }

    static String owner(String source) {
        if (source == null) return "";
        int i = source.lastIndexOf(".client-");
        return i > 0 ? source.substring(0, i) : source;
    }

    private void refuse(KernelEvent origin, String reason) {
        try {
            String payload = KernelEvent.MAPPER.writeValueAsString(Map.of("reason", "access: " + reason));
            KernelEvent err = KernelEvent.withCorrelation(EVT_ERROR, payload, "kernel", origin.correlationId(), origin.sessionId());
            if (origin.correlationId() != null) bus.sendTo(origin.source(), KernelEvent.MAPPER.writeValueAsString(err));
            else bus.route(err);
        } catch (Exception ignored) {}
    }

    private void report(String message) {
        System.err.println("[ACCESS] " + message);
        try {
            bus.route(KernelEvent.of(EVT_SYSERR, KernelEvent.MAPPER.writeValueAsString(
                    Map.of("source", "access", "message", message)), "kernel"));
        } catch (Exception ignored) {}
    }
}
