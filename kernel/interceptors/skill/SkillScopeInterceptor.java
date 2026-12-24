// Shared file — compiled with the kernel when an application asks for it (see below). No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;

/**
 * SkillScopeInterceptor — tells which mission of which agent each capability call belongs to, and
 * holds a mission that received a skill to the capabilities that skill allows.
 *
 * It knows no plugin by name, only these generic contracts:
 *
 *   plugin       "skillProvider": true (plugin.json, top level) — the one plugin whose skills are
 *                believed. Two such plugins: neither is, and no skill is delivered.
 *   capability   "deliversSkill": true (in that plugin) — an agent asks it for a skill.
 *   request      "scopeGuard": true in its payload — only the kernel writes it: the mission is known
 *                and will be limited, so a skill may be delivered. One sent by a caller is removed.
 *   answer       result {…, skill: {id, version, sha256, allow: [{capability, pins?}]}} — from then on
 *                the mission may call only what "allow" lists, and that capability again. "pins" ties
 *                input fields to a value, or to a prefix when it ends in "*" (no ".."). A skill that
 *                came without the mark, late, unreadable or from anyone else is not delivered: the
 *                agent gets an error instead, and works without it.
 *   event        skill.changed {id, version, status} — "suspended": the missions using it may call
 *                nothing more. From any other plugin the event is dropped.
 *
 * A refused call is answered with capability.error and never reaches the tool.
 *
 * Opt-in — no launcher loads it by default. An application declares it in app.json:
 *   "kernel": {"extraSources": ["interceptors/skill/SkillScopeInterceptor.java"],
 *              "interceptors": ["after:AccessInterceptor:SkillScopeInterceptor"]}
 *
 * How a call finds its mission, with nothing asked of the agent:
 *   - a mission opens when someone invokes a capability an agent's plugin.json declares; it is that
 *     request, known by its correlationId, and it ends when the agent answers it;
 *   - an agent repeats the traceId it received in every call it makes, so a call belongs to the open
 *     mission of its (source, traceId);
 *   - none open: a conversation turn, one per (source, traceId), which chat.response ends;
 *   - two or more open (the same agent asked twice at once in one conversation): the call cannot be
 *     told apart. It is counted as ambiguous on each of them and attributed to none;
 *   - no traceId: the call cannot be attributed, and is reported in the kernel's log, once per agent.
 *
 * Two missions of one agent in one trace share the limit of whichever has a skill, and the second is
 * given none. While an agent has a limited mission, a call of its with no traceId is refused.
 *
 *   event  skill.mission.finished {agent, mission, traceId, turn, outcome, ambiguous,
 *                                  calls: [{capability, correlationId}]}
 *          and, when a skill was delivered: skill {id, version, sha256}, refused: [capability].
 *          outcome: "ok" | "error" | "expired" (no answer seen within the limit below).
 *          Names and ids only: never an input, an answer or a session.
 *
 * MK8_SKILL_SCOPE_TTL_SECONDS — how long an unanswered mission is remembered (default 3600); one
 * limited by a skill is reported as expired then, and stays limited until its agent answers.
 * MK8_SKILL_SCOPE_DELIVERY_SECONDS — how long a skill may take to arrive (default 9: less than the 10
 * an agent waits for its briefing, so none is limited by a skill it never read).
 * A value that is not a positive whole number stops the interceptor from loading, and says so.
 */
class SkillScopeInterceptor implements EventInterceptor, InterceptorLifecycle {

    static final String EVT_INVOKE   = "capability.invoke";
    static final String EVT_RESULT   = "capability.result";
    static final String EVT_ERROR    = "capability.error";
    static final String EVT_CHAT     = "chat.response";
    static final String EVT_READY    = "system.catalog.ready";
    static final String EVT_FINISHED = "skill.mission.finished";
    static final String EVT_CHANGED  = "skill.changed";
    static final String TTL_VAR      = "MK8_SKILL_SCOPE_TTL_SECONDS";
    static final String DELIVERY_VAR = "MK8_SKILL_SCOPE_DELIVERY_SECONDS";
    static final long   DEFAULT_TTL_SECONDS = 3_600, DEFAULT_DELIVERY_SECONDS = 9;
    static final String GUARD        = "scopeGuard";
    /** What the agent runtime itself asks the kernel to know the tools: it does nothing, and carries no trace. */
    static final String CAP_CATALOG  = "system.capability.list";

    /** Who runs a mission: the agent and the trace it repeats in its calls. */
    record Key(String agent, String traceId) {}

    static final class Mission {
        final String id;
        final Key key;
        final boolean turn;
        final long openedAt;
        final Map<String, String> calls = new LinkedHashMap<>();   // correlationId → capability
        int ambiguous;
        Skill skill;                                               // null: not limited
        boolean suspended, expired;
        final List<String> refused = new ArrayList<>();
        Mission(String id, Key key, boolean turn, long openedAt) {
            this.id = id; this.key = key; this.turn = turn; this.openedAt = openedAt;
        }
    }

    /** A capability a skill allows, and the input fields it is tied to (empty: any input). */
    record Allowed(String capability, Map<String, String> pins) {}
    record Skill(String id, int version, String sha256, List<Allowed> allow) {}

    /** A skill asked for and not answered yet; mission null: it may not be delivered. */
    record Delivery(String agent, String traceId, JsonNode body, Mission mission, long askedAt) {}

    private final KernelBus bus;
    private final Path scanRoot;
    private final Set<String> scanExclude;
    private final long ttlMs, deliveryMs;
    private volatile Set<String> agents = Set.of();
    private volatile Map<String, Set<String>> providers = Map.of();   // capability → the agents that declare it

    private volatile Set<String> skillProviders = Set.of(), deliveries = Set.of();

    // Guarded by this.
    private final Map<String, Delivery> requested = new HashMap<>();              // correlationId → the request
    private final Map<Key, List<Mission>> open = new HashMap<>();
    private final Set<String> suspended = new HashSet<>();                    // "<skill id> v<version>"
    private final Set<String> untraced = new HashSet<>();

    SkillScopeInterceptor(KernelBus bus, KernelConfig config) {
        this(bus, config, seconds(TTL_VAR, System.getenv(TTL_VAR), DEFAULT_TTL_SECONDS) * 1000,
                seconds(DELIVERY_VAR, System.getenv(DELIVERY_VAR), DEFAULT_DELIVERY_SECONDS) * 1000);
    }

    SkillScopeInterceptor(KernelBus bus, KernelConfig config, long ttlMs, long deliveryMs) {
        this.bus         = bus;
        this.scanRoot    = config != null ? config.scanRoot() : null;
        this.scanExclude = config != null ? config.scanExclude() : Set.of();
        this.ttlMs       = ttlMs;
        this.deliveryMs  = deliveryMs;
    }

    /** The configured limit; unset is the default, anything else that is not a positive number is refused. */
    static long seconds(String name, String value, long byDefault) {
        if (value == null || value.isBlank()) return byDefault;
        try {
            long s = Long.parseLong(value.strip());
            if (s > 0 && s <= Long.MAX_VALUE / 1000) return s;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(name + " must be a positive whole number of seconds, not '" + value + "'");
    }

    @Override public void onStart() { reloadFromDisk(); }

    @Override public Set<String> publishes()  { return Set.of(EVT_FINISHED, EVT_ERROR); }
    @Override public Set<String> subscribes() { return Set.of(EVT_INVOKE, EVT_RESULT, EVT_ERROR, EVT_CHAT, EVT_READY, EVT_CHANGED); }

    @Override
    public boolean handles(String type) {
        return EVT_INVOKE.equals(type) || EVT_RESULT.equals(type) || EVT_ERROR.equals(type)
                || EVT_CHAT.equals(type) || EVT_READY.equals(type) || EVT_CHANGED.equals(type);
    }

    /**
     * True: the event stops here (refused, dropped, or a copy went on in its place). Never throws: the
     * kernel drops a capability event whose interceptor failed, and the caller would wait for nothing.
     */
    @Override
    public boolean intercept(KernelEvent event, String json) {
        try {
            for (Mission m : expire()) publish(m, "expired");
            return switch (event.type()) {
                case EVT_READY   -> { reloadFromDisk(); yield false; }
                case EVT_INVOKE  -> onInvoke(event);
                case EVT_RESULT  -> { if (onDelivered(event)) yield true; onAnswer(event, "ok"); yield false; }
                case EVT_ERROR   -> { forget(event); onAnswer(event, "error"); yield false; }
                case EVT_CHAT    -> { onTurnEnd(event); yield false; }
                case EVT_CHANGED -> onChanged(event);
                default          -> false;
            };
        } catch (Exception e) {
            System.err.println("[SKILL-SCOPE] could not observe " + event.type() + ": " + e.getMessage());
            if (!EVT_INVOKE.equals(event.type()) || !limited(event.source())) return false;
            refuse(event, "the request could not be read");
            return true;
        }
    }

    // ── Which plugins are agents, and what they answer (from the manifests) ───

    void reloadFromDisk() {
        if (scanRoot == null || !Files.isDirectory(scanRoot)) return;
        Map<String, Set<String>> found = new HashMap<>();
        Set<String> from = new TreeSet<>(), deliver = new HashSet<>();
        try {
            for (Path file : PluginScanner.findPluginFiles(scanRoot, scanExclude)) {
                try {
                    JsonNode m = KernelEvent.MAPPER.readTree(file.toFile());
                    String id = m.path("id").asText("");
                    if (!id.isBlank() && m.path("skillProvider").asBoolean(false)) {
                        from.add(id);
                        for (JsonNode c : m.path("capabilities"))
                            if (c.path("deliversSkill").asBoolean(false)) deliver.add(c.path("name").asText());
                    }
                    if (id.isBlank() || !"agent".equals(m.path("type").asText())) continue;
                    Set<String> caps = found.computeIfAbsent(id, k -> new HashSet<>());
                    for (JsonNode c : m.path("capabilities"))
                        if (!c.path("name").asText("").isBlank()) caps.add(c.path("name").asText());
                } catch (Exception e) {
                    System.err.println("[SKILL-SCOPE] unreadable manifest " + file + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            System.err.println("[SKILL-SCOPE] could not read the manifests: " + e.getMessage());
            return;                                                 // what was known stays
        }
        configure(found);
        configureSkills(from, deliver);
    }

    /** The plugins that offer skills and the capabilities that deliver them (tests call it directly). */
    void configureSkills(Set<String> providers, Set<String> capabilities) {
        if (providers.size() > 1 && !providers.equals(skillProviders))
            System.err.println("[SKILL-SCOPE] two skill providers installed " + new TreeSet<>(providers)
                    + ": neither is believed, no skill is delivered until one is removed");
        skillProviders = Set.copyOf(providers);
        deliveries = Set.copyOf(capabilities);
    }

    /** Each agent and the capabilities it declares (tests call it directly). */
    void configure(Map<String, Set<String>> capabilitiesByAgent) {
        Map<String, Set<String>> by = new HashMap<>();
        capabilitiesByAgent.forEach((agent, caps) ->
                caps.forEach(c -> by.computeIfAbsent(c, k -> new HashSet<>()).add(agent)));
        agents = Set.copyOf(capabilitiesByAgent.keySet());
        providers = Map.copyOf(by);
    }

    // ── Missions ──────────────────────────────────────────────────────────────

    private boolean onInvoke(KernelEvent event) throws Exception {
        String corr = event.correlationId(), trace = event.traceId();
        JsonNode payload = KernelEvent.MAPPER.readTree(event.payload());
        String cap  = payload.path("name").asText("");
        if (cap.isBlank()) return false;
        String denied;
        Mission mine = null;
        synchronized (this) {
            denied = denial(event.source(), trace, cap, payload.path("input"));   // whatever its manifest says now
            if (denied == null && corr != null) {
                if (agents.contains(event.source())) mine = attribute(event.source(), trace, corr, cap);
                if (trace != null) for (String agent : providers.getOrDefault(cap, Set.of())) {
                    List<Mission> of = open.computeIfAbsent(new Key(agent, trace), k -> new ArrayList<>());
                    // another interceptor may re-route a copy of the same request: same correlationId
                    if (of.stream().noneMatch(m -> m.id.equals(corr)))
                        of.add(new Mission(corr, new Key(agent, trace), false, System.currentTimeMillis()));
                }
            }
        }
        if (denied != null) {
            System.err.println("[SKILL-SCOPE] Blocked " + cap + " from " + event.source() + " (trace " + trace + "): " + denied);
            refuse(event, denied);
            return true;
        }
        return corr != null && deliveries.contains(cap) && payload instanceof ObjectNode asks && mark(event, asks, mine);
    }

    // ── The limit ─────────────────────────────────────────────────────────────

    /** Null when the agent may make this call; else why not. Called under the lock. */
    private String denial(String agent, String trace, String cap, JsonNode input) {
        if (deliveries.contains(cap) || CAP_CATALOG.equals(cap)) return null;
        if (trace == null)
            return limited(agent) ? "a call with no traceId, while a skill limits " + agent : null;
        String why = null;
        for (Mission m : open.getOrDefault(new Key(agent, trace), List.of())) {
            if (m.skill == null) continue;
            if (m.suspended) why = "the skill '" + m.skill.id() + "' was suspended";
            else if (!allows(m.skill, cap, input))
                why = "the skill '" + m.skill.id() + "' does not allow " + cap + " with this input; it allows only "
                        + m.skill.allow().stream().map(Allowed::capability).distinct().toList();
            else continue;
            m.refused.add(cap);
        }
        return why;
    }

    private synchronized boolean limited(String agent) {
        return open.values().stream().flatMap(List::stream).anyMatch(m -> m.skill != null && m.key.agent().equals(agent));
    }

    static boolean allows(Skill skill, String cap, JsonNode input) {
        return skill.allow().stream().anyMatch(a -> a.capability().equals(cap) && pinned(a.pins(), input));
    }

    /** Each pinned field equal to the input's, or starting with the pin when it ends in "*" (no ".."). */
    static boolean pinned(Map<String, String> pins, JsonNode input) {
        for (var p : pins.entrySet()) {
            JsonNode field = input.path(p.getKey());
            if (!field.isValueNode()) return false;
            String want = p.getValue(), got = field.asText().replace('\\', '/');
            boolean ok = want.endsWith("*") ? got.startsWith(want.substring(0, want.length() - 1)) && !got.contains("..") : got.equals(want);
            if (!ok) return false;
        }
        return true;
    }

    // ── The delivery of a skill ───────────────────────────────────────────────

    /** Writes the mark only the kernel writes; true when a corrected copy went on in the request's place. */
    private boolean mark(KernelEvent event, ObjectNode payload, Mission mine) throws Exception {
        ObjectNode body = payload.deepCopy();
        body.remove("principal");                                   // the AccessInterceptor's, on each pass
        String corr = event.correlationId();
        Delivery known;
        synchronized (this) {
            known = requested.get(corr);
            if (known == null) {
                List<Mission> together = mine == null ? List.of() : open.getOrDefault(mine.key, List.of());
                boolean may = mine != null && skillProviders.size() == 1 && together.stream().allMatch(m -> m.skill == null);
                body.remove(GUARD);
                if (may) body.put(GUARD, true);
                requested.put(corr, new Delivery(event.source(), event.traceId(), body, may ? mine : null, System.currentTimeMillis()));
            }
        }
        if (known != null) {                                        // the copy below, on its way through again
            if (known.agent().equals(event.source()) && Objects.equals(known.traceId(), event.traceId()) && known.body().equals(body))
                return false;
            refuse(event, "this correlationId already belongs to another request");
            return true;
        }
        if (Objects.equals(payload.get(GUARD), body.get(GUARD))) return false;
        payload.remove(GUARD);
        if (body.has(GUARD)) payload.put(GUARD, true);
        try {
            bus.route(new KernelEvent(UUID.randomUUID().toString(), event.type(), KernelEvent.MAPPER.writeValueAsString(payload),
                    event.timestamp(), event.source(), corr, event.sessionId(), event.workflowId(), event.replyTo(),
                    event.traceId(), event.spanId()));
        } catch (Exception e) {
            synchronized (this) { requested.remove(corr); }
            refuse(event, "the request could not be marked");
        }
        return true;
    }

    /** The answer to a delivery request: its skill limits the mission, or is not delivered. */
    private boolean onDelivered(KernelEvent event) {
        String corr = event.correlationId(), why = null;
        if (corr == null) return false;
        synchronized (this) {
            Delivery d = requested.get(corr);
            if (d == null) return false;
            if (!skillProviders.contains(event.source())) {
                System.err.println("[SKILL-SCOPE] dropped an answer from " + event.source() + ", which is not the skill provider");
                return true;
            }
            requested.remove(corr);
            try {
                JsonNode result = KernelEvent.MAPPER.readTree(event.payload()).path("result");
                if (result.isTextual() && result.asText().strip().startsWith("{")) result = KernelEvent.MAPPER.readTree(result.asText());
                if (!result.has("skill")) return false;
                Skill skill = skill(result.path("skill"));
                Mission m = d.mission();
                if (m == null) why = "the mission could not be identified";
                else if (suspended.contains(skill.id() + " v" + skill.version())) why = "it was suspended meanwhile";
                else if (System.currentTimeMillis() - d.askedAt() > deliveryMs) why = "it arrived too late";
                else if (!open.getOrDefault(m.key, List.of()).contains(m) || m.skill != null) why = "the mission is over, or has a skill";
                else m.skill = skill;
            } catch (Exception e) { why = "it could not be read: " + e.getMessage(); }
        }
        if (why == null) return false;
        System.err.println("[SKILL-SCOPE] skill not delivered to " + corr + ": " + why);
        try {
            bus.route(error(event, "skill not delivered: " + why));     // through the chain: whoever waits is told
        } catch (Exception e) { System.err.println("[SKILL-SCOPE] could not answer " + corr + ": " + e.getMessage()); }
        return true;
    }

    static Skill skill(JsonNode n) {
        List<Allowed> allow = new ArrayList<>();
        for (JsonNode a : n.path("allow")) {
            Map<String, String> pins = new LinkedHashMap<>();
            JsonNode p = a.path("pins");
            if (a.path("capability").asText("").isBlank() || !(p.isMissingNode() || p.isObject()))
                throw new IllegalArgumentException("allow needs {capability, pins}");
            for (var f : p.properties()) {
                if (!f.getValue().isValueNode() || f.getValue().isNull()) throw new IllegalArgumentException("a pin is one value");
                pins.put(f.getKey(), f.getValue().asText());
            }
            allow.add(new Allowed(a.path("capability").asText(), pins));
        }
        String id = n.path("id").asText(""), sha = n.path("sha256").asText("");
        if (id.isBlank() || sha.isBlank() || !n.path("version").isInt() || allow.isEmpty())
            throw new IllegalArgumentException("a skill needs id, version, sha256 and allow");
        return new Skill(id, n.path("version").asInt(), sha, List.copyOf(allow));
    }

    private synchronized void forget(KernelEvent event) {
        if (event.correlationId() != null) requested.remove(event.correlationId());
    }

    /** Suspended: the missions using that skill may call nothing more. Not from the provider: dropped. */
    private boolean onChanged(KernelEvent event) throws Exception {
        if (skillProviders.size() != 1 || !skillProviders.contains(event.source())) {
            System.err.println("[SKILL-SCOPE] dropped skill.changed from " + event.source() + " (provider: " + skillProviders + ")");
            return true;
        }
        JsonNode p = KernelEvent.MAPPER.readTree(event.payload());
        String id = p.path("id").asText(""), one = id + " v" + p.path("version").asText();
        synchronized (this) {
            if (!"suspended".equals(p.path("status").asText())) { suspended.remove(one); return false; }
            suspended.add(one);                                     // its answer may still be on the way
            for (List<Mission> of : open.values()) for (Mission m : of)
                if (m.skill != null && m.skill.id().equals(id) && m.skill.version() == p.path("version").asInt()) m.suspended = true;
        }
        return false;
    }

    private void refuse(KernelEvent origin, String reason) {
        if (origin.correlationId() == null) return;                 // nobody waits
        try {
            bus.sendTo(origin.source(), KernelEvent.MAPPER.writeValueAsString(error(origin, reason)));
        } catch (Exception e) { System.err.println("[SKILL-SCOPE] could not answer " + origin.source() + ": " + e.getMessage()); }
    }

    private static KernelEvent error(KernelEvent of, String reason) throws Exception {
        return KernelEvent.withCorrelation(EVT_ERROR, KernelEvent.MAPPER.writeValueAsString(Map.of("reason", "skill scope: " + reason)),
                "kernel", of.correlationId(), of.sessionId());
    }

    /** A call an agent makes: to its open mission, or its conversation turn. Null: it cannot be told. */
    private Mission attribute(String agent, String trace, String corr, String cap) {
        if (trace == null) {
            if (untraced.add(agent))
                System.err.println("[SKILL-SCOPE] " + agent + " called " + cap + " without a traceId: its calls cannot be attributed");
            return null;
        }
        Key key = new Key(agent, trace);
        List<Mission> of = open.computeIfAbsent(key, k -> new ArrayList<>());
        for (Mission m : of) if (m.calls.containsKey(corr)) return m;                    // a re-routed copy
        List<Mission> asked = of.stream().filter(m -> !m.turn).toList();
        if (asked.size() > 1) { asked.forEach(m -> m.ambiguous++); return null; }
        Mission mine = !asked.isEmpty() ? asked.get(0) : of.stream().filter(m -> m.turn).findFirst().orElse(null);
        if (mine == null) of.add(mine = new Mission("turn:" + trace, key, true, System.currentTimeMillis()));
        mine.calls.put(corr, cap);
        return mine;
    }

    /** The agent answered a request: that mission is over (an answer to anything else is not one). */
    private void onAnswer(KernelEvent event, String outcome) {
        String corr = event.correlationId();
        if (corr == null || !agents.contains(event.source())) return;
        List<Mission> ended = new ArrayList<>();
        synchronized (this) {
            // Whoever answered did the work; the other providers of the capability (an auction) did not.
            for (var it = open.values().iterator(); it.hasNext(); ) {
                List<Mission> of = it.next();
                of.removeIf(m -> {
                    if (m.turn || !m.id.equals(corr)) return false;
                    if (m.key.agent().equals(event.source())) ended.add(m);
                    return true;
                });
                if (of.isEmpty()) it.remove();
            }
        }
        for (Mission m : ended) if (!m.expired) publish(m, outcome);
    }

    /** The agent answered the conversation: its turn in that trace is over. */
    private void onTurnEnd(KernelEvent event) {
        if (event.traceId() == null) return;
        Mission ended = null;
        synchronized (this) {
            Key key = new Key(event.source(), event.traceId());
            List<Mission> of = open.getOrDefault(key, List.of());
            for (Mission m : of) if (m.turn) ended = m;
            if (ended != null) { of.remove(ended); if (of.isEmpty()) open.remove(key); }
        }
        if (ended != null && !ended.expired) publish(ended, "ok");
    }

    /**
     * Missions nobody answered in time (a caller that gave up, an agent that died): forgotten — except
     * one a skill limits, whose agent may still be at work: forgetting it would lift the limit.
     */
    private synchronized List<Mission> expire() {
        long limit = System.currentTimeMillis() - ttlMs;
        List<Mission> gone = new ArrayList<>();
        for (var it = open.values().iterator(); it.hasNext(); ) {
            List<Mission> of = it.next();
            of.removeIf(m -> {
                if (m.expired || m.openedAt > limit) return false;
                gone.add(m);
                return !(m.expired = m.skill != null);
            });
            if (of.isEmpty()) it.remove();
        }
        requested.values().removeIf(d -> d.askedAt() <= limit);
        return gone;
    }

    /** How many missions are being followed (tests). */
    synchronized int following() { return open.values().stream().mapToInt(List::size).sum(); }

    private void publish(Mission m, String outcome) {
        try {
            List<Map<String, String>> calls = new ArrayList<>();
            m.calls.forEach((corr, cap) -> calls.add(Map.of("capability", cap, "correlationId", corr)));
            Map<String, Object> said = new LinkedHashMap<>(Map.of(
                    "agent", m.key.agent(), "mission", m.id, "traceId", m.key.traceId(), "turn", m.turn,
                    "outcome", outcome, "ambiguous", m.ambiguous, "calls", calls));
            if (m.skill != null) {
                said.put("skill", Map.of("id", m.skill.id(), "version", m.skill.version(), "sha256", m.skill.sha256()));
                said.put("refused", List.copyOf(m.refused));
            }
            bus.route(KernelEvent.of(EVT_FINISHED, KernelEvent.MAPPER.writeValueAsString(said), "kernel"));
        } catch (Exception e) {
            System.err.println("[SKILL-SCOPE] could not report a mission: " + e.getMessage());
        }
    }
}
