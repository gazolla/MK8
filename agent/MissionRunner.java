// Shared file — included via //SOURCES in Agent.java

import dev.langchain4j.data.message.*;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.OutputStream;
import java.util.*;

/**
 * MissionRunner — instantiated once per mission (virtual thread).
 * Owns all per-mission state that was previously scattered as local variables
 * in Agent.runMission().
 */
public class MissionRunner {

    // ── Defaults (used when config.agent() is absent) ───────────────────────────
    static final int  DEFAULT_MAX_ROUNDS      = 5;
    static final int  DEFAULT_MAX_TOOL_CALLS   = 20;
    static final int  DEFAULT_MAX_DELEGATIONS  = 3;
    /** A limit is no one's failure: the model must converge, not escalate it as a problem. */
    /** The log line of a limit reached — RoutingEval reads it to flag a flow that did not fit its budget. */
    static String limitLine(String what, int limit, String originalSession, String internalSession) {
        return "BUDGET-LIMIT " + what + " (" + limit + ") session=" + (originalSession != null ? originalSession : internalSession);
    }

    static final String LIMIT_HINT = " — a budget limit, not a failure: make no more calls of this kind;"
            + " answer now with what you already have and say in one line what is still missing.";

    // ── Tuning ──────────────────────────────────────────────────────────────────
    static final String PREFIX_AGENT_TOOL            = "agent_";   // delegations vs. plain tools
    static final int    DEDUP_THRESHOLD              = 3;           // identical call count that triggers a stop
    static final int    DELEGATION_RESULT_MAX        = 64_000;      // truncate sub-agent outputs
    static final long   CAPABILITY_CACHE_TTL_SECONDS = 1_800;       // cache a successful capability answer
    static final String EMPTY_RESPONSE               = "[Empty response]";

    private final AgentCore core;
    private final CapabilityRouter router;
    private final BlackboardClient blackboard;

    // Per-mission state (instance fields, not static)
    private int toolCalls          = 0;
    private int delegations        = 0;
    private boolean hadSuccessfulTool = false;
    private Map<String, Integer> toolCallCounts = new HashMap<>();
    private Map<String, String>  localToolMap   = Map.of();
    private Map<String, Set<String>> localObjects = Map.of();  // capability → the fields that take only an object
    private Set<String>          localBackground = Set.of();   // capabilities that declare the tag "background"
    private boolean respond = true;   // false: compute the answer, publish nothing (silent turn)

    MissionRunner(AgentCore core, CapabilityRouter router, BlackboardClient blackboard) {
        this.core      = core;
        this.router    = router;
        this.blackboard = blackboard;
    }

    /** Runs the mission without publishing its answer or error (the caller uses the return value). */
    MissionRunner silent() { respond = false; return this; }

    /** Whether this agent hears how a background workflow ended (an eventTrigger on workflow.dag.result). */
    boolean receivesBackgroundResults() {
        return core.config.eventTriggers().stream().anyMatch(t -> "workflow.dag.result".equals(t.event()));
    }

    // ── Main mission loop ─────────────────────────────────────────────────────

    String run(ChatMemory memory, String internalSession,
             String correlationId, String originalSession,
             String originalQuery, OutputStream out) throws Exception {
        return run(memory, internalSession, correlationId, originalSession, originalQuery, correlationId == null, out);
    }

    String run(ChatMemory memory, String internalSession,
             String correlationId, String originalSession,
             String originalQuery, boolean chatMode, OutputStream out) throws Exception {

        int maxRounds      = core.config.agent() != null ? core.config.agent().maxRoundsOrDefault()      : DEFAULT_MAX_ROUNDS;
        int maxToolCalls   = core.config.agent() != null ? core.config.agent().maxToolCallsOrDefault()   : DEFAULT_MAX_TOOL_CALLS;
        int maxDelegations = core.config.agent() != null ? core.config.agent().maxDelegationsOrDefault() : DEFAULT_MAX_DELEGATIONS;
        int toolResultMax  = core.config.agent() != null ? core.config.agent().toolResultMaxOrDefault()  : AgentConfig.AgentView.DEFAULT_TOOL_RESULT_MAX;

        // Prompt and tools from the SkillLoader (refreshed on system.catalog.ready). The first mission
        // may arrive before the catalog: fetch it first, so the prompt carries the catalog section.
        if (!core.skillLoader.snapshot().fromCatalog()) core.refreshTools(out);
        SkillLoader.Snapshot snap = core.skillLoader.snapshot();
        String briefing = briefing(originalQuery != null ? originalQuery : lastUserText(memory), originalSession, out);
        String staticSystemPrompt = briefing.isEmpty() ? snap.prompt() : snap.prompt() + "\n\n" + briefing;
        SkillLoader.DiscoveredTools dt = snap.tools();
        List<ToolSpecification> allTools = dt.specs();
        localToolMap = dt.toolToCapability();
        localBackground = dt.background();
        localObjects    = dt.objects();

        for (int round = 1; round <= maxRounds; round++) {
            // Fix 2: stop offering tools once tool budget is exhausted — forces text answer.
            // Delegation budget is enforced per-request (++delegations > maxDelegations),
            // not here — agents with maxDelegations=0 still need tool access.
            // The last round offers no tools either: a mission always ends with an answer.
            boolean budgetExhausted = toolCalls >= maxToolCalls || round == maxRounds;

            List<ToolSpecification> tools = budgetExhausted ? null : allTools;

            // Load dynamic instruction warning and timestamp separately to preserve prompt caching
            String dynamicWarning = SkillLoader.getDynamicInstruction(core.config, round, toolCalls);

            List<ChatMessage> msgs = new ArrayList<>();
            msgs.add(SystemMessage.from(staticSystemPrompt));
            List<ChatMessage> history = new ArrayList<>(memory.messages());
            if (dynamicWarning != null && !dynamicWarning.isEmpty()) {
                if (!history.isEmpty()) {
                    int lastIdx = history.size() - 1;
                    ChatMessage lastMsg = history.get(lastIdx);
                    if (lastMsg instanceof ToolExecutionResultMessage toolMsg) {
                        String newText = toolMsg.text() + "\n\n[SYSTEM INSTRUCTION]\n" + dynamicWarning;
                        history.set(lastIdx, ToolExecutionResultMessage.from(toolMsg.id(), toolMsg.toolName(), newText));
                    } else if (lastMsg instanceof UserMessage userMsg) {
                        String newText = userMsg.singleText() + "\n\n[SYSTEM INSTRUCTION]\n" + dynamicWarning;
                        history.set(lastIdx, UserMessage.from(newText));
                    } else {
                        history.add(UserMessage.from("[SYSTEM INSTRUCTION]\n" + dynamicWarning));
                    }
                } else {
                    history.add(UserMessage.from("[SYSTEM INSTRUCTION]\n" + dynamicWarning));
                }
            }
            msgs.addAll(history);

            core.logDebug("message history sequence for session " + internalSession + ":");
            for (int i = 0; i < msgs.size(); i++) {
                ChatMessage m = msgs.get(i);
                if (m instanceof SystemMessage sm) {
                    core.logDebug("  [" + i + "] SYSTEM: " + core.truncate(sm.text(), 80));
                } else if (m instanceof UserMessage um) {
                    core.logDebug("  [" + i + "] USER: " + core.truncate(um.singleText() != null ? um.singleText() : "", 80));
                } else if (m instanceof AiMessage am) {
                    core.logDebug("  [" + i + "] ASSISTANT: text=" + (am.text() != null ? core.truncate(am.text(), 80) : "null") + ", toolCalls=" + am.hasToolExecutionRequests());
                } else if (m instanceof ToolExecutionResultMessage tm) {
                    core.logDebug("  [" + i + "] TOOL_RESULT: name=" + tm.toolName() + ", id=" + tm.id() + ", text=" + core.truncate(tm.text(), 80));
                } else {
                    core.logDebug("  [" + i + "] UNKNOWN (" + m.getClass().getSimpleName() + ")");
                }
            }

            AiMessage ai;
            try {
                core.log("round=" + round + " calling LLM session=" + internalSession);
                long llmStartMs = System.currentTimeMillis();
                Response<AiMessage> resp = (tools != null && !tools.isEmpty())
                        ? core.llm.generate(msgs, tools)
                        : core.llm.generate(msgs);
                publishLlmUsage(resp, correlationId, originalSession, System.currentTimeMillis() - llmStartMs, out);
                ai = resp.content();
                if (ai.hasToolExecutionRequests()) {
                    List<ToolExecutionRequest> sanitizedRequests = new ArrayList<>();
                    boolean modified = false;
                    for (ToolExecutionRequest req : ai.toolExecutionRequests()) {
                        if (req.id() == null || req.id().isBlank()) {
                            req = ToolExecutionRequest.builder()
                                    .id("call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16))
                                    .name(req.name())
                                    .arguments(req.arguments())
                                    .build();
                            modified = true;
                        }
                        sanitizedRequests.add(req);
                    }
                    if (modified) {
                        ai = AiMessage.from(sanitizedRequests);
                    }
                }
            } catch (Exception | Error e) {   // an Error too: whoever waits gets an answer, never silence
                e.printStackTrace();
                String keyProblem = e instanceof Exception ex ? core.keyProblem(ex) : null;
                String errMsg = keyProblem != null ? keyProblem : "LLM call failed: " + e.getMessage();
                if (respond) core.logWarn(errMsg); else core.logError(errMsg);   // answered vs. nobody told
                if (respond) core.publishError(errMsg, keyProblem != null, chatMode, correlationId, originalSession, out);
                return "Error: " + errMsg;
            }
            memory.add(ai);

            if (!ai.hasToolExecutionRequests()) {
                String text = ai.text() != null ? ai.text() : "";
                // Fix 5: Llama/open-source models sometimes emit function-call JSON as plain text
                // when no tools are available (budgetExhausted). Detect and force another round.
                if (looksLikeHallucinatedToolCall(text) && round < maxRounds) {
                    core.log("⚠ Hallucinated function call in text output — injecting error to force convergence");
                    memory.add(SystemMessage.from(
                        "Your last response contained raw JSON resembling a function call, but no tool was invoked. " +
                        "You do not have tools available right now. " +
                        "Please write a plain text answer synthesizing everything you have found so far."));
                    continue;
                }
                if (originalSession != null && originalQuery != null && hadSuccessfulTool && core.reuseAnswers()
                        && !looksLikeHallucinatedToolCall(text)) {
                    blackboard.write(core.capabilityCacheKey(originalQuery), BlackboardClient.SCOPE_SESSION,
                            originalSession, text, CAPABILITY_CACHE_TTL_SECONDS, out);
                }
                if (respond) core.publishAnswer(text, chatMode, correlationId, originalSession, out);
                return text;
            }

            for (ToolExecutionRequest req : ai.toolExecutionRequests()) {
                String name = req.name();
                boolean isDelegation = name.startsWith(PREFIX_AGENT_TOOL);

                // Fix 6: dedup check BEFORE budget — dedup'd calls must not consume the tool budget
                // The whole arguments are the key: a call that only adds or fixes a field near the
                // end (e.g. a missing "summary" after a long "dag") is a different call, not a repeat.
                String argsKey = req.arguments() != null ? req.arguments() : "";
                int callCount = toolCallCounts.merge(name + ":" + argsKey, 1, Integer::sum);
                if (callCount >= DEDUP_THRESHOLD) {
                    memory.add(ToolExecutionResultMessage.from(req,
                        "Error: this exact tool call has been made " + callCount +
                        " times with identical arguments and returned the same result. " +
                        "Stop repeating it. Use the information you already have to produce your final answer now."));
                    continue;
                }

                if (isDelegation && ++delegations > maxDelegations) {
                    core.log(limitLine("max delegations reached", maxDelegations, originalSession, internalSession));
                    memory.add(ToolExecutionResultMessage.from(req,
                        "Error: max delegations reached (" + maxDelegations + ")" + LIMIT_HINT));
                    continue;
                }
                if (!isDelegation && ++toolCalls > maxToolCalls) {
                    core.log(limitLine("max tool calls reached", maxToolCalls, originalSession, internalSession));
                    memory.add(ToolExecutionResultMessage.from(req,
                        "Error: max tool calls reached (" + maxToolCalls + ")" + LIMIT_HINT));
                    continue;
                }

                if (isDelegation && chatMode && originalSession != null) {
                    blackboard.writeConversationContext(memory, originalSession, out);
                }

                core.log((isDelegation ? "→ delegation" : "→ tool")
                        + " name=" + name + " session=" + internalSession);

                // Fix 3: use local per-mission map instead of global static map
                String originalCap = localToolMap.get(name);
                String result;
                if (originalCap == null) {
                    result = "Error: tool `" + name + "` is not available. Only call tools from the provided list.";
                } else {
                    boolean shared = isDelegation && originalSession != null;    // a colleague, for the owner's request
                    if (shared) core.publishStatus(originalSession, "🔄 " + core.config.id() + " → " + originalCap, out);
                    // in the background when this caller lists it (agent.background), or when the callee declares it
                    // (tag "background") and this caller can receive the result (a workflow.dag.result trigger)
                    boolean background = shared && ((localBackground.contains(originalCap) && receivesBackgroundResults())
                            || (core.config.agent() != null && core.config.agent().backgroundOrEmpty().contains(originalCap)));
                    long started = System.currentTimeMillis();
                    try {
                        String args = CapabilityRouter.objectArgs(req.arguments(), localObjects.getOrDefault(originalCap, Set.of()));
                        result = background
                                ? router.invokeInBackground(originalCap, args, originalSession, out)
                                : router.invokeCapability(originalCap, args, originalSession, out);
                    } catch (IllegalArgumentException e) {
                        result = "Error: " + e.getMessage();
                    }
                    if (isDelegation) core.log(teamLine(core.config.id(), originalCap,
                            System.currentTimeMillis() - started, result, background, chatMode));
                    if (shared) blackboard.appendCaseJournal(originalSession,
                            BlackboardClient.journalLine(core.config.id(), originalCap, result), out);
                }

                core.log("← " + (isDelegation ? "delegation" : "tool")
                        + " result: " + core.truncate(result, 120));

                if (result == null || !result.startsWith("Error:")) hadSuccessfulTool = true;

                // Truncate overly long tool outputs to prevent context-window bloat
                String processedResult = result != null ? result : "";
                if (processedResult.isBlank()) {
                    processedResult = EMPTY_RESPONSE;
                }
                int maxLength = isDelegation ? DELEGATION_RESULT_MAX : toolResultMax;
                if (processedResult.length() > maxLength) {
                    int originalLength = processedResult.length();
                    processedResult = processedResult.substring(0, maxLength)
                        + "\n... [truncated " + (originalLength - maxLength) + " characters for token efficiency]";
                }

                memory.add(ToolExecutionResultMessage.from(req, processedResult));
            }
        }

        // Fallback: pick the last AiMessage with no tool requests (best effort)
        String last = memory.messages().stream()
            .filter(m -> m instanceof AiMessage am && !am.hasToolExecutionRequests())
            .reduce((a, b) -> b)
            .map(m -> ((AiMessage) m).text())
            .orElse("Max rounds reached without a final answer.");
        if (respond) core.publishAnswer(last, chatMode, correlationId, originalSession, out);
        return last;
    }

    /** Detects when an open-source model emits a function-call JSON object as plain text. */
    static boolean looksLikeHallucinatedToolCall(String text) {
        if (text == null || text.isBlank()) return false;
        String t = text.strip();
        return t.startsWith("{")
            && (t.contains("\"type\"") || t.contains("\"name\""))
            && (t.contains("\"function\"") || t.contains("\"parameters\""));
    }

    // ── Team indicators (KPIs): one [TEAM] line per delegation, read by launcher/TeamReport ──

    /** "[TEAM] from=<me> to=<capability> ms=<n> outcome=<…> mode=<chat|background|task>". */
    static final long BRIEFING_TIMEOUT_SECONDS = 10;

    /**
     * agent.briefing: one capability asked, before the first round, about this task ("about" = the
     * task text); its answer ("content" of an object, else the text) is added to this mission's
     * system prompt under the configured title — e.g. the team lessons that match the task. Nothing
     * configured, nothing found or any failure: no briefing (the mission never waits on it for long).
     */
    String briefing(String task, String sessionId, OutputStream out) {
        JsonNode b = core.config.agent() != null ? core.config.agent().briefingOrNull() : null;
        if (b == null || task == null || task.isBlank()) return "";
        String cap = b.path("capability").asText();
        String r = router.trySingleInvoke(cap, briefingInput(b, task), sessionId, out, BRIEFING_TIMEOUT_SECONDS);
        String section = briefingSection(b, r);
        core.log(section.isEmpty() ? "briefing from " + cap + ": nothing (" + core.truncate(r, 120) + ")"
                                   : "← briefing from " + cap + ": " + (section.lines().count() - 1) + " line(s)");
        return section;
    }

    /** The briefing capability's input: its configured input plus "about" = the task (capped). */
    static String briefingInput(JsonNode b, String task) {
        ObjectNode input = b.path("input").isObject() ? ((ObjectNode) b.get("input")).deepCopy() : KernelEvent.MAPPER.createObjectNode();
        return input.put("about", task.length() > 2000 ? task.substring(0, 2000) : task).toString();
    }

    /** "## title\n<text>" from the reply ("content" of an object, else the text); "" when empty or an error. */
    static String briefingSection(JsonNode b, String reply) {
        if (reply == null || reply.startsWith("Error:")) return "";
        String text = reply.strip();
        if (text.startsWith("{"))
            try { text = KernelEvent.MAPPER.readTree(text).path("content").asText("").strip(); }
            catch (Exception e) { return ""; }
        return text.isEmpty() ? "" : "## " + b.path("title").asText("Briefing") + "\n" + text;
    }

    static String lastUserText(ChatMemory memory) {
        List<ChatMessage> m = memory.messages();
        for (int i = m.size() - 1; i >= 0; i--)
            if (m.get(i) instanceof UserMessage u && u.hasSingleText()) return u.singleText();
        return null;
    }

    static String teamLine(String from, String capability, long ms, String result, boolean background, boolean chat) {
        return "[TEAM] from=" + from + " to=" + capability + " ms=" + ms + " outcome=" + outcomeOf(result)
                + " mode=" + (background ? "background" : chat ? "chat" : "task");
    }

    /** ok · rejected (a review said no) · sbar (a failure report) · timeout · error. */
    static String outcomeOf(String result) {
        if (result == null || result.isBlank()) return "error";
        if (result.startsWith("Error: invocation timed out")) return "timeout";
        if (result.startsWith("Error")) return "error";
        if (result.contains("SITUATION:") || result.contains("failed at step") || result.startsWith("OUTCOME: needs_owner")) return "sbar";
        if (result.contains("approved: no")) return "rejected";
        return "ok";
    }

    /** Publishes a lightweight {@code llm.usage} event on the bus when the provider reports tokenUsage. */
    void publishLlmUsage(Response<AiMessage> resp, String correlationId, String sessionId, long latencyMs, OutputStream out) {
        if (resp == null || resp.tokenUsage() == null || out == null) return;
        try {
            var tu = resp.tokenUsage();
            String label = (core.llm instanceof LlmProviders.Failover f && f.lastUsed != null)
                    ? f.lastUsed
                    : (!core.llmChain.isEmpty() ? core.llmChain.get(0).label() : "");
            String provider = "", model = label;
            int slash = label.indexOf('/');
            if (slash > 0 && !label.startsWith("http")) {
                provider = label.substring(0, slash);
                model = label.substring(slash + 1);
            }
            String payload = buildLlmUsagePayload(core.config.id(), provider, model,
                    tu.inputTokenCount(), tu.outputTokenCount(), tu.totalTokenCount(), latencyMs);
            KernelEvent evt = KernelEvent.withCorrelation("llm.usage", payload, core.config.id(), correlationId, sessionId);
            PluginBase.publishSafe(evt, out);
        } catch (Exception e) {
            core.logDebug("llm.usage publish skipped: " + e.getMessage());
        }
    }

    static String buildLlmUsagePayload(
            String agent, String provider, String model,
            Integer inputTokens, Integer outputTokens, Integer totalTokens, long latencyMs) {
        ObjectNode n = KernelEvent.MAPPER.createObjectNode();
        n.put("agent", agent != null ? agent : "");
        if (provider != null && !provider.isBlank()) n.put("provider", provider);
        if (model != null && !model.isBlank()) n.put("model", model);
        if (inputTokens != null)  n.put("inputTokens", inputTokens);
        if (outputTokens != null) n.put("outputTokens", outputTokens);
        if (totalTokens != null)  n.put("totalTokens", totalTokens);
        n.put("latencyMs", Math.max(0L, latencyMs));
        return n.toString();
    }
}
