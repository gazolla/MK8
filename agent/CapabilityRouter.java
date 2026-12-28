// Shared file — included via //SOURCES in Agent.java

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.OutputStream;
import java.util.*;
import java.util.concurrent.*;

/**
 * CapabilityRouter — invokes capabilities and sub-agents over UDS,
 * and resolves the pending futures when results/errors arrive.
 *
 * MK8 note: on-demand loading is no longer the agent's job. The kernel's
 * CapabilityInterceptor auto-spawns an on-demand provider and queues the invoke
 * until it registers (draining on capability.register). So invokeCapability simply
 * publishes capability.invoke and waits — the interceptor handles spawn + queue.
 * This removes the MK7 plugin.load + poll-until-registered dance entirely.
 */
public class CapabilityRouter {

    // ── Event types ─────────────────────────────────────────────────────────────
    static final String EVT_CAPABILITY_INVOKE   = "capability.invoke";

    // ── Tuning ──────────────────────────────────────────────────────────────────
    static final String PREFIX_AGENT_CAPABILITY = "agent.";   // sub-agent capabilities (long missions)
    static final long   TOOL_TIMEOUT_SECONDS    = 90;
    static final String NOT_CALLED = ". Nothing was called: correct it and call again.";

    private final AgentConfig config;
    private final AgentCore core;
    final Map<String, CompletableFuture<String>> pendingInvocations = new ConcurrentHashMap<>();

    CapabilityRouter(AgentConfig config, AgentCore core) {
        this.config = config;
        this.core   = core;
    }

    // ── Resolve incoming capability.result ────────────────────────────────────

    void resolveInvocation(KernelEvent event) {
        String corrId = event.correlationId();
        if (corrId == null) return;
        CompletableFuture<String> f = pendingInvocations.get(corrId);
        if (f == null) return;
        try {
            JsonNode p = KernelEvent.MAPPER.readTree(event.payload());
            // A bare {"result": …} is unwrapped; a payload with more fields (e.g. the items of an
            // RSS feed next to a one-line summary) reaches the model whole, so no data is dropped.
            if (p.has("result") && p.size() == 1) {
                JsonNode resNode = p.get("result");
                f.complete(resNode.isTextual() ? resNode.asText() : resNode.toString());
            } else {
                f.complete(event.payload());
            }
        } catch (Exception e) {
            f.complete(event.payload());
        }
    }

    // ── Resolve incoming capability.error ─────────────────────────────────────

    void resolveInvocationError(KernelEvent event) {
        String corrId = event.correlationId();
        if (corrId == null) return;
        CompletableFuture<String> f = pendingInvocations.get(corrId);
        if (f == null) return;
        try {
            JsonNode p = KernelEvent.MAPPER.readTree(event.payload());
            f.complete("Error: " + (p.has("reason") ? p.get("reason").asText() : event.payload()));
        } catch (Exception e) {
            f.complete("Error: " + event.payload());
        }
    }

    /**
     * The model is offered objects as text (SkillLoader.element): {@code objects}, the fields that take
     * nothing but an object ("field[]": a list of them), are read here, so a capability gets what its
     * schema declares. One that is not an object is refused before the call, with the place, for the
     * model to correct.
     */
    static String objectArgs(String argsJson, Set<String> objects) {
        if (objects.isEmpty() || argsJson == null) return argsJson;
        JsonNode args;
        try { args = KernelEvent.MAPPER.readTree(argsJson); } catch (Exception e) { return argsJson; }   // said by the call itself
        if (!((args.path("input").isObject() ? args.get("input") : args) instanceof ObjectNode input)) return argsJson;
        boolean read = false;
        for (String field : objects) {
            if (field.endsWith("[]")) {
                if (!(input.get(field.substring(0, field.length() - 2)) instanceof ArrayNode list)) continue;
                for (int i = 0; i < list.size(); i++) if (isText(list.get(i))) { list.set(i, object(field, list.get(i).asText())); read = true; }
            } else if (isText(input.get(field))) {
                input.set(field, object(field, input.get(field).asText()));
                read = true;
            }
        }
        return read ? args.toString() : argsJson;
    }

    private static boolean isText(JsonNode n) { return n != null && n.isTextual() && !n.asText().isBlank(); }

    private static JsonNode object(String field, String text) {
        try {
            JsonNode value = KernelEvent.MAPPER.readTree(text);
            if (value.isObject()) return value;
            throw new IllegalArgumentException("\"" + field + "\" must be a JSON object" + NOT_CALLED);
        } catch (JsonProcessingException e) {
            int at = e.getLocation() == null ? text.length() : (int) Math.clamp(e.getLocation().getCharOffset(), 0, text.length());
            throw new IllegalArgumentException("\"" + field + "\" is not valid JSON near «"
                    + text.substring(Math.max(0, at - 30), Math.min(text.length(), at + 10)) + "»: " + e.getOriginalMessage() + NOT_CALLED);
        }
    }

    // ── Invoke a capability over UDS ──────────────────────────────────────────

    String invokeCapability(String capabilityName, String argsJson, String sessionId, OutputStream out) {
        argsJson = argsJson
            .replace("\\$0", "$0")
            .replace("\\$@", "$@")
            .replace("\\$?", "$?");

        // Agents may run long missions; tools are quicker. The timeout also absorbs
        // on-demand spawn latency, since the kernel queues the invoke until ready.
        long timeoutSec = !capabilityName.startsWith(PREFIX_AGENT_CAPABILITY) ? TOOL_TIMEOUT_SECONDS
                : config != null && config.agent() != null ? config.agent().delegationTimeoutSecondsOrDefault()
                : AgentConfig.AgentView.DEFAULT_DELEGATION_TIMEOUT_SECONDS;
        return trySingleInvoke(capabilityName, argsJson, sessionId, out, timeoutSec);
    }

    static final String WORKFLOW_SUBMIT = "system.workflow.submit";
    static final String BACKGROUND_NOTE = "\nStarted in the background: the result arrives in this conversation as a new"
            + " message. Tell the owner in one sentence that you are on it, and stop.";

    /**
     * Long work (agent.background) as a one-task workflow: the caller is free at once, the status line
     * still shows each step, and the workflow's result comes back to the caller's triggers.
     */
    String invokeInBackground(String capabilityName, String argsJson, String sessionId, OutputStream out) {
        String dag;
        try { dag = backgroundDag(capabilityName, argsJson); } catch (Exception e) { return "Error: " + e.getMessage(); }
        String r = invokeCapability(WORKFLOW_SUBMIT, dag, sessionId, out);
        return r.startsWith("Error") ? r : r + BACKGROUND_NOTE;
    }

    /** {"dag":{"tasks":[{"id":<last word>,"capability":…,"input":…}]}} — the input as the delegation would send it. */
    static String backgroundDag(String capabilityName, String argsJson) throws Exception {
        JsonNode args  = KernelEvent.MAPPER.readTree(argsJson);
        JsonNode input = args.has("input") ? args.get("input") : args;
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", capabilityName.substring(capabilityName.lastIndexOf('.') + 1));
        task.put("capability", capabilityName);
        task.put("input", input);
        return KernelEvent.MAPPER.writeValueAsString(Map.of("dag", Map.of("tasks", List.of(task))));
    }

    String trySingleInvoke(String capabilityName, String argsJson,
                                   String sessionId, OutputStream out, long timeoutSec) {
        String corrId = UUID.randomUUID().toString();
        CompletableFuture<String> future = new CompletableFuture<>();
        pendingInvocations.put(corrId, future);
        try {
            JsonNode argsNode  = KernelEvent.MAPPER.readTree(argsJson);
            JsonNode inputNode = argsNode.has("input") ? argsNode.get("input") : argsNode;

            String invocationJson = KernelEvent.MAPPER.writeValueAsString(Map.of(
                "name",  capabilityName,
                "input", inputNode
            ));

            PluginBase.publish(
                    KernelEvent.withCorrelation(EVT_CAPABILITY_INVOKE, invocationJson,
                            config.id(), corrId, sessionId),
                    out);
            return future.get(timeoutSec, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            return "Error: invocation timed out after " + timeoutSec + " seconds";
        } catch (Exception e) {
            return "Error: " + e.getMessage();
        } finally {
            pendingInvocations.remove(corrId);
        }
    }
}
