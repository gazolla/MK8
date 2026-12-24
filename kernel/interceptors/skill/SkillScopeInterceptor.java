// Shared file — compiled with the kernel when an application asks for it (see below). No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;

/**
 * SkillScopeInterceptor — tells which mission of which agent each capability call belongs to.
 *
 * It only observes: it never refuses, changes or delays an event. It is the base for limiting an
 * agent to what the skill it is using allows, which is NOT implemented yet.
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
 *   event  skill.mission.finished {agent, mission, traceId, turn, outcome, ambiguous,
 *                                  calls: [{capability, correlationId}]}
 *          outcome: "ok" | "error" | "expired" (no answer seen within the limit below).
 *          Names and ids only: never an input, an answer or a session.
 *
 * MK8_SKILL_SCOPE_TTL_SECONDS — how long an unanswered mission is remembered (default 3600). A value
 * that is not a positive whole number stops the interceptor from loading, and says so.
 */
class SkillScopeInterceptor implements EventInterceptor, InterceptorLifecycle {

    static final String EVT_INVOKE   = "capability.invoke";
    static final String EVT_RESULT   = "capability.result";
    static final String EVT_ERROR    = "capability.error";
    static final String EVT_CHAT     = "chat.response";
    static final String EVT_READY    = "system.catalog.ready";
    static final String EVT_FINISHED = "skill.mission.finished";
    static final String TTL_VAR      = "MK8_SKILL_SCOPE_TTL_SECONDS";
    static final long   DEFAULT_TTL_SECONDS = 3_600;

    /** Who runs a mission: the agent and the trace it repeats in its calls. */
    record Key(String agent, String traceId) {}

    static final class Mission {
        final String id;
        final Key key;
        final boolean turn;
        final long openedAt;
        final Map<String, String> calls = new LinkedHashMap<>();   // correlationId → capability
        int ambiguous;
        Mission(String id, Key key, boolean turn, long openedAt) {
            this.id = id; this.key = key; this.turn = turn; this.openedAt = openedAt;
        }
    }

    private final KernelBus bus;
    private final Path scanRoot;
    private final Set<String> scanExclude;
    private final long ttlMs;
    private volatile Set<String> agents = Set.of();
    private volatile Map<String, Set<String>> providers = Map.of();   // capability → the agents that declare it

    // Guarded by this.
    private final Map<Key, List<Mission>> open = new HashMap<>();
    private final Set<String> untraced = new HashSet<>();

    SkillScopeInterceptor(KernelBus bus, KernelConfig config) {
        this(bus, config, ttlSeconds(System.getenv(TTL_VAR)) * 1000);
    }

    SkillScopeInterceptor(KernelBus bus, KernelConfig config, long ttlMs) {
        this.bus         = bus;
        this.scanRoot    = config != null ? config.scanRoot() : null;
        this.scanExclude = config != null ? config.scanExclude() : Set.of();
        this.ttlMs       = ttlMs;
    }

    /** The configured limit; unset is the default, anything else that is not a positive number is refused. */
    static long ttlSeconds(String value) {
        if (value == null || value.isBlank()) return DEFAULT_TTL_SECONDS;
        try {
            long s = Long.parseLong(value.strip());
            if (s > 0 && s <= Long.MAX_VALUE / 1000) return s;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(TTL_VAR + " must be a positive whole number of seconds, not '" + value + "'");
    }

    @Override public void onStart() { reloadFromDisk(); }

    @Override public Set<String> publishes()  { return Set.of(EVT_FINISHED); }
    @Override public Set<String> subscribes() { return Set.of(EVT_INVOKE, EVT_RESULT, EVT_ERROR, EVT_CHAT, EVT_READY); }

    @Override
    public boolean handles(String type) {
        return EVT_INVOKE.equals(type) || EVT_RESULT.equals(type) || EVT_ERROR.equals(type)
                || EVT_CHAT.equals(type) || EVT_READY.equals(type);
    }

    /** Never consumes an event, and never throws: the kernel drops a capability event whose interceptor failed. */
    @Override
    public boolean intercept(KernelEvent event, String json) {
        try {
            List<Mission> expired = expire();
            for (Mission m : expired) publish(m, "expired");
            switch (event.type()) {
                case EVT_READY  -> reloadFromDisk();
                case EVT_INVOKE -> onInvoke(event);
                case EVT_RESULT -> onAnswer(event, "ok");
                case EVT_ERROR  -> onAnswer(event, "error");
                case EVT_CHAT   -> onTurnEnd(event);
                default         -> { }
            }
        } catch (Exception e) {
            System.err.println("[SKILL-SCOPE] could not observe " + event.type() + ": " + e.getMessage());
        }
        return false;
    }

    // ── Which plugins are agents, and what they answer (from the manifests) ───

    void reloadFromDisk() {
        if (scanRoot == null || !Files.isDirectory(scanRoot)) return;
        Map<String, Set<String>> found = new HashMap<>();
        try {
            for (Path file : PluginScanner.findPluginFiles(scanRoot, scanExclude)) {
                try {
                    JsonNode m = KernelEvent.MAPPER.readTree(file.toFile());
                    String id = m.path("id").asText("");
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

    private void onInvoke(KernelEvent event) throws Exception {
        String corr = event.correlationId(), trace = event.traceId();
        String cap  = KernelEvent.MAPPER.readTree(event.payload()).path("name").asText("");
        if (corr == null || cap.isBlank()) return;                  // nobody could be answered
        synchronized (this) {
            if (agents.contains(event.source())) attribute(event.source(), trace, corr, cap);
            if (trace == null) return;
            for (String agent : providers.getOrDefault(cap, Set.of())) {
                List<Mission> of = open.computeIfAbsent(new Key(agent, trace), k -> new ArrayList<>());
                // another interceptor may re-route a copy of the same request: same correlationId
                if (of.stream().noneMatch(m -> m.id.equals(corr)))
                    of.add(new Mission(corr, new Key(agent, trace), false, System.currentTimeMillis()));
            }
        }
    }

    /** A call an agent makes: to its open mission, or its conversation turn. */
    private void attribute(String agent, String trace, String corr, String cap) {
        if (trace == null) {
            if (untraced.add(agent))
                System.err.println("[SKILL-SCOPE] " + agent + " called " + cap + " without a traceId: its calls cannot be attributed");
            return;
        }
        Key key = new Key(agent, trace);
        List<Mission> of = open.computeIfAbsent(key, k -> new ArrayList<>());
        if (of.stream().anyMatch(m -> m.calls.containsKey(corr))) return;               // a re-routed copy
        List<Mission> asked = of.stream().filter(m -> !m.turn).toList();
        if (asked.size() > 1) { asked.forEach(m -> m.ambiguous++); return; }
        Mission mine = !asked.isEmpty() ? asked.get(0) : of.stream().filter(m -> m.turn).findFirst().orElse(null);
        if (mine == null) of.add(mine = new Mission("turn:" + trace, key, true, System.currentTimeMillis()));
        mine.calls.put(corr, cap);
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
        for (Mission m : ended) publish(m, outcome);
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
        if (ended != null) publish(ended, "ok");
    }

    /** Missions nobody answered in time (a caller that gave up, an agent that died): forgotten. */
    private synchronized List<Mission> expire() {
        long limit = System.currentTimeMillis() - ttlMs;
        List<Mission> gone = new ArrayList<>();
        for (var it = open.values().iterator(); it.hasNext(); ) {
            List<Mission> of = it.next();
            of.removeIf(m -> m.openedAt <= limit && gone.add(m));
            if (of.isEmpty()) it.remove();
        }
        return gone;
    }

    /** How many missions are being followed (tests). */
    synchronized int following() { return open.values().stream().mapToInt(List::size).sum(); }

    private void publish(Mission m, String outcome) {
        try {
            List<Map<String, String>> calls = new ArrayList<>();
            m.calls.forEach((corr, cap) -> calls.add(Map.of("capability", cap, "correlationId", corr)));
            bus.route(KernelEvent.of(EVT_FINISHED, KernelEvent.MAPPER.writeValueAsString(Map.of(
                    "agent", m.key.agent(), "mission", m.id, "traceId", m.key.traceId(), "turn", m.turn,
                    "outcome", outcome, "ambiguous", m.ambiguous, "calls", calls)), "kernel"));
        } catch (Exception e) {
            System.err.println("[SKILL-SCOPE] could not report a mission: " + e.getMessage());
        }
    }
}
