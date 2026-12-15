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
 *   access.policy may also carry, per principal, any other generic fields (e.g. "home", "areas"),
 *   and at the top "revokedSessions": [prefix…] — sessions that may no longer act at all.
 *
 * Refused by tag (docs/kiwi/family-f7-plano.md §3.2): a principal may carry "deny": [tag…] — from
 * her conversations (a group's included) she calls no capability whose manifest "tags" hold one of
 * them; the refusal adds her "denyNote", if any. Without a conversation (a plugin, a routine) it
 * goes on, as for "guarded".
 *
 * Who calls — the "principal" stamp (docs/kiwi/family-f2-plano.md §2): a capability.invoke whose
 * session belongs to a principal of the believed policy reaches its provider with
 *   "principal": {id, name, guarded, primary, …the principal's other generic fields}
 * added to its payload (never its accounts or sessions) — or "principal": {} when the policy knows
 * nobody in that conversation (a group, a stranger) — so a provider learns who calls by reading
 * its own request — no policy to hear, no cache. Only the kernel writes that field: one sent by a
 * caller is always removed. The event is immutable, so a stamped request is a copy re-routed
 * through the interceptors (same type, source, correlation, session, trace); its second pass goes
 * straight on. No policy: nothing is stamped, nothing changes.
 *
 * A shared conversation (docs/kiwi/family-f3-plano.md §3): access.policy may carry
 *   "groups": [{session, area}] — a group conversation ("tg--100123") tied to one area. A person's
 * session in it is "<group session>:<user>" ("tg--100123:77", "tg--100123:77-ab12" after a reset);
 * it belongs to the principal whose own session is "<prefix>-<user>" ("tg-77", the prefix being
 * the group session's up to its first "-"), and only if the group's area is one of hers. She is
 * stamped reduced to the group: home and areas = that area alone, guarded and notices false,
 * "shared": true. Anyone else there, or a group not tied to an area: nobody ({}). Her revoked
 * sessions are revoked in every group too.
 *
 * Decisions, checked in memory on every capability.invoke (no call to anyone):
 *   - a revoked session (any capability)                             → refused
 *   - the session's principal "deny"s one of the capability's tags   → refused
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

    record Principal(String id, boolean guarded, List<String> sessions, JsonNode stamp) {}
    record Policy(List<Principal> principals, boolean allowUnknown, List<String> revoked, Map<String, String> groups) {}

    /** Fields of a principal that never go into a stamp. */
    static final Set<String> NOT_STAMPED = Set.of("sessions", "accounts");
    /** Ids of the stamped copies this interceptor re-routed (their second pass goes straight on). */
    private final Set<String> restamped = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final KernelBus bus;
    private final Path scanRoot;
    private final Set<String> scanExclude;
    private volatile Set<String> guarded   = Set.of();
    private volatile Map<String, Set<String>> tags = Map.of();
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
            case EVT_INVOKE -> onInvoke(event);
            default         -> false;
        };
    }

    // ── What is guarded, and who may tell the policy (from the manifests) ─────

    void reloadFromDisk() {
        if (scanRoot == null || !Files.isDirectory(scanRoot)) return;
        Set<String> caps = new HashSet<>(), prov = new TreeSet<>();
        Map<String, Set<String>> tagged = new HashMap<>();
        try {
            for (Path file : PluginScanner.findPluginFiles(scanRoot, scanExclude)) {
                try {
                    JsonNode m = KernelEvent.MAPPER.readTree(file.toFile());
                    String id = m.path("id").asText("");
                    if (id.isBlank()) continue;
                    if (m.path("accessPolicy").asBoolean(false)) prov.add(id);
                    for (JsonNode c : m.path("capabilities")) {
                        String name = c.path("name").asText("");
                        if (name.isBlank()) continue;
                        if (c.path("guarded").asBoolean(false)) caps.add(name);
                        if (c.path("tags").isArray() && !c.path("tags").isEmpty())
                            tagged.computeIfAbsent(name, k -> new HashSet<>()).addAll(texts(c.path("tags")));
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        configure(caps, prov);
        configureTags(tagged);
    }

    /** Each capability's manifest tags (what a principal's "deny" refers to; tests call it directly). */
    void configureTags(Map<String, Set<String>> capabilityTags) {
        Map<String, Set<String>> copy = new HashMap<>();
        capabilityTags.forEach((k, v) -> copy.put(k, Set.copyOf(v)));
        tags = Map.copyOf(copy);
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
                var stamp = KernelEvent.MAPPER.createObjectNode();
                n.fields().forEachRemaining(f -> { if (!NOT_STAMPED.contains(f.getKey())) stamp.set(f.getKey(), f.getValue()); });
                list.add(new Principal(n.path("id").asText(""), n.path("guarded").asBoolean(false), texts(n.path("sessions")), stamp));
            }
            Map<String, String> groups = new HashMap<>();
            for (JsonNode g : p.path("groups"))
                if (!g.path("session").asText("").isBlank() && !g.path("area").asText("").isBlank())
                    groups.put(g.path("session").asText(), g.path("area").asText());
            policy = new Policy(List.copyOf(list), "allow".equals(p.path("unknownSessions").asText("")),
                    texts(p.path("revokedSessions")), Map.copyOf(groups));
        } catch (Exception e) {
            System.err.println("[ACCESS] unreadable access.policy from " + from + ": " + e.getMessage());
            return false;
        }
        return true;
    }

    static List<String> texts(JsonNode a) {
        List<String> l = new ArrayList<>();
        a.forEach(x -> { if (!x.asText("").isBlank()) l.add(x.asText()); });
        return List.copyOf(l);
    }

    // ── The check, then the stamp ─────────────────────────────────────────────

    /** True when the request was refused or re-routed stamped (the original stops here). */
    boolean onInvoke(KernelEvent event) {
        if (restamped.remove(event.id())) return false;                  // our stamped copy: checked already
        com.fasterxml.jackson.databind.node.ObjectNode payload;
        try {
            JsonNode n = KernelEvent.MAPPER.readTree(event.payload());
            if (!n.isObject()) return false;
            payload = (com.fasterxml.jackson.databind.node.ObjectNode) n;
        } catch (Exception e) { return false; }
        String cap = payload.path("name").asText(""), session = event.sessionId();
        String denied = denial(cap, session);
        if (denied != null) {
            System.err.println("[ACCESS] Blocked " + cap + " in session " + session + ": " + denied);
            refuse(event, denied);
            return true;
        }
        boolean known = session != null && !session.isBlank() && policy != null && providers.size() == 1;
        Principal who = known ? principalOf(policy, session) : null;
        if (!known && !payload.has("principal")) return false;          // nothing to stamp or remove
        payload.remove("principal");
        if (known) payload.set("principal", who != null ? who.stamp() : KernelEvent.MAPPER.createObjectNode());
        try {
            KernelEvent copy = new KernelEvent(java.util.UUID.randomUUID().toString(), event.type(),
                    KernelEvent.MAPPER.writeValueAsString(payload), event.timestamp(), event.source(), event.correlationId(),
                    event.sessionId(), event.workflowId(), event.replyTo(), event.traceId(), event.spanId());
            restamped.add(copy.id());
            bus.route(copy);
        } catch (Exception e) {
            System.err.println("[ACCESS] could not re-route a stamped request: " + e.getMessage());
            refuse(event, "the request could not be stamped");
        }
        return true;
    }

    /** Null when the session may make this call; else why not. */
    String denial(String cap, String session) {
        if (session == null || session.isBlank() || providers.isEmpty()) return null;
        Policy known = policy;
        if (known != null && providers.size() == 1
                && (owns(known.revoked(), session) || owns(known.revoked(), personSession(known, session))))
            return "this conversation no longer has access";
        if (known != null && providers.size() == 1) {
            Principal who = principalOf(known, session);
            String tag = who == null ? null : deniedTag(who.stamp(), tags.getOrDefault(cap, Set.of()));
            if (tag != null) {
                String note = who.stamp().path("denyNote").asText("");
                return cap + " is not allowed for '" + who.id() + "' (" + tag + ")" + (note.isBlank() ? "" : " — " + note);
            }
        }
        if (!guarded.contains(cap)) return null;
        Policy p = policy;
        if (p == null || providers.size() > 1) return cap + " is guarded and the access policy is not loaded";
        Principal who = principalOf(p, session);
        if (who == null) return p.allowUnknown() ? null : cap + " is guarded: this conversation belongs to nobody the policy knows";
        return who.guarded() ? null : cap + " is guarded: '" + who.id() + "' may not call it";
    }

    /** The first of the principal's "deny" tags the capability carries, or null. */
    static String deniedTag(JsonNode stamp, Set<String> capTags) {
        if (capTags.isEmpty()) return null;
        for (JsonNode t : stamp.path("deny")) if (capTags.contains(t.asText())) return t.asText();
        return null;
    }

    static Principal principalOf(Policy p, String session) {
        String group = groupOf(p, session);
        if (group == null) {
            for (Principal pr : p.principals()) if (owns(pr.sessions(), session)) return pr;
            return null;
        }
        String area = p.groups().get(group), mine = personSession(p, session);
        for (Principal pr : p.principals()) {
            if (!owns(pr.sessions(), mine)) continue;
            boolean member = false;
            for (JsonNode a : pr.stamp().path("areas")) member |= a.asText().equals(area);
            if (!member) return null;
            var stamp = pr.stamp().deepCopy();
            if (stamp instanceof com.fasterxml.jackson.databind.node.ObjectNode o) {
                o.put("home", area).put("guarded", false).put("notices", false).put("shared", true);
                o.putArray("areas").add(area);
            }
            return new Principal(pr.id(), false, List.of(), stamp);              // reduced to the group
        }
        return null;
    }

    /** The group conversation a session is a person's session in ("tg--100123" for "tg--100123:77"), or null. */
    static String groupOf(Policy p, String session) {
        int colon = session == null ? -1 : session.indexOf(':');
        if (colon <= 0) return null;
        String g = session.substring(0, colon);
        return p.groups().containsKey(g) ? g : null;
    }

    /** "tg--100123:77-ab12" → "tg-77-ab12": the person's own session the group session stands for ("" if none). */
    static String personSession(Policy p, String session) {
        String g = groupOf(p, session);
        if (g == null || g.indexOf('-') <= 0) return "";
        return g.substring(0, g.indexOf('-')) + "-" + session.substring(g.length() + 1);
    }

    /** A session is covered by a prefix when it equals it or starts with it followed by "-". */
    static boolean owns(List<String> prefixes, String session) {
        for (String s : prefixes) if (session.equals(s) || session.startsWith(s + "-")) return true;
        return false;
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
