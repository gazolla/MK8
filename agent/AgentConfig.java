// Shared file — included via //SOURCES in Agent.java (no JBang header).

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AgentConfig — Adapter around the kernel's {@link PluginConfig} for the agent layer.
 *
 * Shared manifest fields (id, type, lifecycle, llm defaults, core agent limits) are
 * delegated to PluginConfig (single source of truth, kernel untouched). Agent-only
 * extensions (toolResultMax, delegationTimeoutSeconds, background, briefing, include,
 * skillsDir, eventTriggers) live here. Views and lists are built once at construction.
 */
public final class AgentConfig {

    private final PluginConfig pc;
    private final AgentView agentView;
    private final LlmView llmView;
    private final List<EventTrigger> triggers;
    private final List<CapabilityDecl> capabilities;

    private AgentConfig(PluginConfig pc) {
        this.pc = pc;
        this.agentView = pc.raw().has("agent") ? new AgentView(pc) : null;
        this.llmView = pc.raw().has("llm") ? new LlmView(pc) : null;
        List<EventTrigger> tr = new ArrayList<>();
        for (JsonNode t : pc.raw().path("eventTriggers")) {
            String filterEquals = t.path("filterEquals").asText(null);
            if (SELF.equals(filterEquals)) filterEquals = pc.id();
            tr.add(new EventTrigger(t.path("event").asText(""), t.path("filterField").asText(null), filterEquals,
                    t.path("respondToChat").asBoolean(true), t.path("sessionField").asText("sessionId"),
                    t.path("promptTemplate").asText("")));
        }
        this.triggers = List.copyOf(tr);
        List<CapabilityDecl> caps = new ArrayList<>();
        for (JsonNode c : pc.capabilities()) caps.add(new CapabilityDecl(c));
        this.capabilities = List.copyOf(caps);
    }

    public static AgentConfig of(PluginConfig pc)        { return new AgentConfig(pc); }
    public static AgentConfig load(String jsonPath) throws Exception {
        return new AgentConfig(PluginConfig.load(jsonPath));
    }

    // ── Root (delegated) ──────────────────────────────────────────────────────
    public String       id()          { return pc.id(); }
    public String       type()        { return pc.type(); }
    public String       version()     { return pc.version(); }
    public String       description() { return pc.description(); }
    public JsonNode     raw()         { return pc.raw(); }
    public PluginConfig plugin()      { return pc; }   // underlying config for PluginBoot

    // ── Cached nested views (null when the block is absent) ───────────────────
    public AgentView agent()          { return agentView; }
    public LlmView   llm()            { return llmView; }
    /** thinking.status — shown to the user while a chat message is being answered; null when absent. */
    public String    thinkingStatus() { return pc.thinkingStatus(); }

    /** eventTriggers[] — bus events that start a conversation turn; empty when absent. */
    public List<EventTrigger> eventTriggers() { return triggers; }

    /** filterEquals value that stands for this agent's own id. */
    static final String SELF = "$self";

    /**
     * One eventTriggers[] entry: when {@code event} arrives and (if set) payload[filterField]
     * equals filterEquals, the agent runs a conversation turn in the session named by
     * payload[sessionField] (else the event's session), prompted with promptTemplate.
     * {{field}} in the template is replaced by the payload field (empty when missing).
     */
    public record EventTrigger(String event, String filterField, String filterEquals,
                               boolean respondToChat, String sessionField, String promptTemplate) {

        private static final Pattern FIELD = Pattern.compile("\\{\\{(\\w+)}}");

        public boolean matches(String type, JsonNode payload) {
            if (!event.equals(type)) return false;
            return filterField == null || payload.path(filterField).asText("").equals(filterEquals);
        }

        public String session(JsonNode payload, String eventSession) {
            String s = payload.path(sessionField).asText("");
            return !s.isBlank() ? s : eventSession;
        }

        /** The template with {{field}} placeholders filled from the payload. */
        public String render(JsonNode payload) {
            Matcher m = FIELD.matcher(promptTemplate);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                JsonNode v = payload.path(m.group(1));
                String text = v.isMissingNode() || v.isNull() ? "" : v.isValueNode() ? v.asText() : v.toString();
                m.appendReplacement(sb, Matcher.quoteReplacement(text));
            }
            return m.appendTail(sb).toString();
        }
    }

    public List<CapabilityDecl> capabilitiesOrEmpty() { return capabilities; }

    // ── agent.* view ──────────────────────────────────────────────────────────
    public static final class AgentView {
        private final PluginConfig pc;
        AgentView(PluginConfig pc) { this.pc = pc; }

        public int          maxRoundsOrDefault()       { return pc.agentMaxRounds(); }
        public int          maxToolCallsOrDefault()    { return pc.agentMaxToolCalls(); }
        public int          maxDelegationsOrDefault()  { return pc.agentMaxDelegations(); }
        public int          maxConcurrentOrDefault()   { return pc.agentMaxConcurrent(); }
        /** Default cap on one plain tool output kept in the conversation (a full payload, e.g. 20 feed items). */
        public static final int DEFAULT_TOOL_RESULT_MAX = 12_000;
        /** agent.toolResultMax: raise it for an agent that must see whole files (the creator). */
        public int          toolResultMaxOrDefault()   { return pc.raw().path("agent").path("toolResultMax").asInt(DEFAULT_TOOL_RESULT_MAX); }
        public boolean      seeInternalToolsOrDefault()          { return pc.agentSeeInternalTools(); }
        /** The whole kernel catalog as text in the system prompt (a planner names capabilities it does not call). */
        public boolean      catalogInPromptOrDefault()           { return pc.agentCatalogInPrompt(); }
        /**
         * agent.teamInPrompt — "The team" in the prompt, from the catalog: true (default) → "summary"
         * (each colleague's owns / delivers / ask it for); "full" → every field of each card plus the
         * route table built from them (the front door: whoever talks to the owner); false → "off".
         */
        public String teamModeOrDefault() {
            JsonNode n = pc.raw().path("agent").path("teamInPrompt");
            if (n.isBoolean()) return n.asBoolean() ? "summary" : "off";
            return "full".equals(n.asText("")) ? "full" : "off".equals(n.asText("")) ? "off" : "summary";
        }
        public List<String> toolTagsOrDefault()        { return pc.agentToolTags(); }
        /**
         * agent.reuseAnswers — true (default): the same request in the same conversation is answered
         * from the blackboard for a while. false: always done again — an agent that acts on the world
         * (a page, a form) where the same words may now have another outcome.
         */
        public boolean reuseAnswersOrDefault() { return pc.raw().path("agent").path("reuseAnswers").asBoolean(true); }
        /** How long a delegation to another agent may take (agent.delegationTimeoutSeconds): raise it for one that waits on long work. */
        public static final int DEFAULT_DELEGATION_TIMEOUT_SECONDS = 600;
        public int delegationTimeoutSecondsOrDefault() { return pc.raw().path("agent").path("delegationTimeoutSeconds").asInt(DEFAULT_DELEGATION_TIMEOUT_SECONDS); }
        /** Delegations always run in the background as a one-task workflow (agent.background), e.g. ["agent.create"]. */
        public List<String> backgroundOrEmpty() { return texts("background"); }
        /**
         * agent.briefing {capability, input?, title?}: called at the start of every mission with the
         * task under "about"; its answer joins that mission's system prompt. Null when absent.
         */
        public JsonNode briefingOrNull() {
            JsonNode b = pc.raw().path("agent").path("briefing");
            return b.isObject() && !b.path("capability").asText("").isBlank() ? b : null;
        }
        /** Extra prompt files shared with other agents (agent.include), relative to the skills directory. */
        public List<String> includeOrEmpty()    { return texts("include"); }
        private List<String> texts(String key) {
            List<String> out = new ArrayList<>();
            pc.raw().path("agent").path(key).forEach(n -> out.add(n.asText()));
            return out;
        }
        /** Relative skills directory; defaults to "." (the agent's own folder). */
        public String       skillsDir()                { return pc.raw().path("agent").path("skillsDir").asText("."); }
    }

    // ── llm.* view ──────────────────────────────────────────────────────────────
    public static final class LlmView {
        private final PluginConfig pc;
        LlmView(PluginConfig pc) { this.pc = pc; }

        public String modelOrDefault()      { return pc.llmModel(); }
        public String baseUrlOrDefault()    { return pc.llmBaseUrl(); }
        public String apiKeyEnvOrDefault()  { return pc.llmApiKeyEnv(); }
        public int    maxTokensOrDefault()  { return pc.llmMaxTokens(); }
        public double temperatureOrDefault(){ return pc.llmTemperature(); }
    }

    // ── capabilities[] entry (raw-node backed) ────────────────────────────────
    public static final class CapabilityDecl {
        private final JsonNode c;
        CapabilityDecl(JsonNode c) { this.c = c; }

        public String   name()        { return c.path("name").asText(); }
        public String   description() { return c.path("description").asText(null); }
        public String   version()     { return c.path("version").asText(null); }
        public String   triggerEvent(){
            String t = c.path("triggerEvent").asText(null);
            return (t != null && t.isBlank()) ? null : t;
        }
        public boolean  exclusiveOrDefault() { return c.path("exclusive").asBoolean(false); }
        public double   bidWeightOrDefault() { return c.path("bidWeight").asDouble(1.0); }
        public boolean  internalOrDefault()  { return c.path("internal").asBoolean(false); }
        /** Tags as a JSON array node (null when absent) — ready to embed in a payload. */
        public JsonNode tags()        { JsonNode t = c.path("tags"); return t.isArray() ? t : null; }
        public JsonNode inputSchema() { return c.path("inputSchema"); }
    }
}
