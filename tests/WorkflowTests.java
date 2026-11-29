///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/system/workflow/WorkflowEngine.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * WorkflowTests — durability and recovery of the Kiwi WorkflowEngine.
 *
 * Run from anywhere:   jbang tests/WorkflowTests.java
 * Exit code 0 = all passed, 1 = at least one failure.
 *
 * The engine runs in-process against a throw-away SQLite file; everything it publishes is
 * captured from its output stream. A "restart" drops all in-memory state and calls recover(),
 * exactly what a new engine process does after connecting.
 */
public class WorkflowTests {

    static int passed = 0, failed = 0;

    static final String CHAIN = """
            {"tasks":[
              {"id":"t1","capability":"tool.fetch","input":{"q":"java"}},
              {"id":"t2","capability":"tool.mail","dependsOn":["t1"]%s},
              {"id":"t3","capability":"tool.report","dependsOn":["t2"],
               "input":{"from":"{{t1.output.result}}","mail":"{{t2.output.result}}"}}]}
            """;

    public static void main(String[] args) {
        test("recovery: interrupted non-idempotent task fails, nothing re-run", WorkflowTests::interruptedTaskFails);
        test("recovery: idempotent task re-run, DONE outputs kept",            WorkflowTests::idempotentTaskResumes);
        test("recovery: onFailure retryTask re-runs a non-idempotent task",    WorkflowTests::retryTaskResumes);
        test("cancel: system.workflow.cancel skips pending tasks",            WorkflowTests::cancelCapability);
        test("status: survives a restart",                                    WorkflowTests::statusSurvivesRestart);
        test("voice: agent-submitted DAG is announced to the agent, not the chat", WorkflowTests::agentOriginNoChat);
        test("voice: non-agent submitter still gets a chat.response",         WorkflowTests::nonAgentOriginChats);
        test("store: a second engine on the same database is refused",       WorkflowTests::secondEngineRefused);
        test("budget: a refused DAG starts nothing and tells the caller why", WorkflowTests::budgetRefuses);
        test("status: one workflow comes with its task outputs",             WorkflowTests::statusWithOutputs);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    static void interruptedTaskFails() throws Exception {
        var bus = freshEngine();
        String wf = submit(CHAIN.formatted(""), bus);
        answer(invokeOf(bus, "tool.fetch"), "fetched", bus);
        check(invokeOf(bus, "tool.mail") != null, "t2 dispatched before the restart");

        var after = restart(cap -> false);
        check(invokeOf(after, "tool.fetch") == null, "t1 (DONE) not re-run");
        check(invokeOf(after, "tool.mail") == null,  "t2 (non-idempotent) not re-run");
        check(status(wf).equals("ERROR"), "workflow finished as ERROR, got " + status(wf));
        check(published(after, "workflow.dag.error") != null, "workflow.dag.error published");
    }

    static void idempotentTaskResumes() throws Exception {
        var bus = freshEngine();
        String wf = submit(CHAIN.formatted(""), bus);
        answer(invokeOf(bus, "tool.fetch"), "fetched", bus);
        JsonNode oldT2 = invokeOf(bus, "tool.mail");

        var after = restart("tool.mail"::equals);
        check(invokeOf(after, "tool.fetch") == null, "t1 (DONE) not re-run");
        JsonNode newT2 = invokeOf(after, "tool.mail");
        check(newT2 != null, "t2 (idempotent) re-dispatched");
        check(published(after, "blackboard.write") != null, "t1 output re-written to the blackboard");

        answer(oldT2, "late", after);
        check(invokeOf(after, "tool.report") == null, "late answer with the old correlationId ignored");

        answer(newT2, "mailed", after);
        JsonNode t3 = invokeOf(after, "tool.report");
        check(t3 != null, "t3 dispatched after t2");
        String t3Input = KernelEvent.MAPPER.readTree(t3.path("payload").asText()).path("input").toString();
        check(t3Input.contains("fetched") && t3Input.contains("mailed"), "t3 receives both outputs: " + t3Input);

        answer(t3, "reported", after);
        check(status(wf).equals("DONE"), "workflow DONE, got " + status(wf));
    }

    static void retryTaskResumes() throws Exception {
        var bus = freshEngine();
        submit(CHAIN.formatted(",\"onFailure\":{\"action\":\"retryTask\",\"maxAttempts\":2}"), bus);
        answer(invokeOf(bus, "tool.fetch"), "fetched", bus);

        var after = restart(cap -> false);
        check(invokeOf(after, "tool.mail") != null, "t2 re-dispatched because the DAG allows retries");
    }

    static void cancelCapability() throws Exception {
        var bus = freshEngine();
        String wf = submit(CHAIN.formatted(""), bus);
        JsonNode t1 = invokeOf(bus, "tool.fetch");

        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.cancel",
                "{\"name\":\"system.workflow.cancel\",\"input\":{\"workflowId\":\"" + wf + "\"}}",
                "agent", "cancel-1", "s1")), bus);
        check("cancel-1".equals(published(bus, "capability.result", "cancel-1")), "caller answered");
        check(published(bus, "workflow.dag.cancelled") != null, "workflow.dag.cancelled published");
        check(status(wf).equals("CANCELLED"), "status CANCELLED, got " + status(wf));

        answer(t1, "too late", bus);
        check(invokeOf(bus, "tool.mail") == null, "answers after cancel are ignored");

        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.cancel",
                "{\"input\":{\"workflowId\":\"nope\"}}", "agent", "cancel-2", "s1")), bus);
        check("cancel-2".equals(published(bus, "capability.error", "cancel-2")), "unknown workflow → error");
    }

    static void statusSurvivesRestart() throws Exception {
        var bus = freshEngine();
        String wf = submit("{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.fetch\"}]}", bus);
        answer(invokeOf(bus, "tool.fetch"), "ok", bus);

        var after = restart(cap -> false);
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.status",
                "{\"input\":{\"workflowId\":\"" + wf + "\"}}", "agent", "st-1", "s1")), after);
        JsonNode reply = events(after).stream()
                .filter(e -> e.path("type").asText().equals("capability.result")
                          && e.path("correlationId").asText().equals("st-1")).findFirst().orElseThrow();
        check(reply.path("payload").asText().contains("DONE"), "status read from the store: " + reply);
    }

    static void agentOriginNoChat() throws Exception {
        var bus = freshEngine();
        WorkflowEngine.isAgent = "agent"::equals;
        submit("{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.fetch\"}]}", bus);
        answer(invokeOf(bus, "tool.fetch"), "ok", bus);

        JsonNode result = KernelEvent.MAPPER.readTree(published(bus, "workflow.dag.result"));
        check(result.path("originAgent").asText().equals("agent"), "originAgent is the submitter: " + result);
        check(result.path("status").asText().equals("DONE"), "status DONE");
        check(result.path("summary").asText().contains("completed"), "summary included");
        check(result.path("sessionId").asText().equals("s1"), "session of the request");
        check(published(bus, "chat.response") == null, "the engine does not talk to the chat");
    }

    static void nonAgentOriginChats() throws Exception {
        var bus = freshEngine();   // isAgent → false (e.g. dev/Dev.java submitted it)
        submit("{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.fetch\"}]}", bus);
        answer(invokeOf(bus, "tool.fetch"), "ok", bus);
        check(published(bus, "workflow.dag.result") != null, "outcome event published");
        check(published(bus, "chat.response") != null, "chat.response fallback for a non-agent submitter");
    }

    static void budgetRefuses() throws Exception {
        var bus = freshEngine();
        List<String> asked = new ArrayList<>();
        WorkflowEngine.authorize = (who, dag) -> { asked.add(who + ":" + dag.get("tasks").size()); return "daily workflow limit reached (4/4)"; };
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.submit",
                "{\"name\":\"system.workflow.submit\",\"input\":{\"dag\":" + CHAIN.formatted("") + "}}", "steward", "sub-b", "s1")), bus);
        check(asked.equals(List.of("steward:3")), "budget asked for the submitter and task count: " + asked);
        check("sub-b".equals(published(bus, "capability.error", "sub-b")), "caller gets an error");
        String err = events(bus).stream().filter(e -> e.path("type").asText().equals("capability.error"))
                .map(e -> e.path("payload").asText()).findFirst().orElse("");
        check(err.contains("daily workflow limit"), "reason passed on: " + err);
        check(invokeOf(bus, "tool.fetch") == null, "no task dispatched");
        check(WorkflowEngine.store.statuses().isEmpty(), "no workflow stored");
    }

    static void statusWithOutputs() throws Exception {
        var bus = freshEngine();
        String wf = submit("{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.fetch\"}]}", bus);
        answer(invokeOf(bus, "tool.fetch"), "fetched-data", bus);
        var out = new ByteArrayOutputStream();
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.status",
                "{\"input\":{\"workflowId\":\"" + wf + "\"}}", "steward", "st-1", "s1")), out);
        JsonNode reply = KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(published(out, "capability.result")).path("result").asText());
        check(reply.path("status").asText().equals("DONE"), "status DONE: " + reply);
        check(reply.path("originAgent").asText().equals("agent"), "submitter named: " + reply);
        check(reply.path("tasks").path("t1").path("output").asText().contains("fetched-data"), "task output included: " + reply);
    }

    static void secondEngineRefused() throws Exception {
        Path db = Files.createTempDirectory("mk8wf").resolve("workflows.db");
        WorkflowStore first = WorkflowStore.open(db);
        String refused = null;
        long t0 = System.currentTimeMillis();
        try (WorkflowStore second = WorkflowStore.open(db, 400)) {
            // must not get here
        } catch (IllegalStateException e) {
            refused = e.getMessage();
        }
        check(refused != null && refused.contains("another workflow engine"), "second open refused: " + refused);
        check(System.currentTimeMillis() - t0 >= 400, "waited for the lock before refusing");
        first.close();
        try (WorkflowStore again = WorkflowStore.open(db)) {
            check(again.statuses() != null, "database usable again once the first engine closed it");
        }
    }

    // ── Engine driving ────────────────────────────────────────────────────────

    /** Clean in-memory state and a new database file. */
    static ByteArrayOutputStream freshEngine() throws Exception {
        if (WorkflowEngine.store != null) WorkflowEngine.store.close();
        WorkflowEngine.store = WorkflowStore.open(Files.createTempDirectory("mk8wf").resolve("workflows.db"));
        WorkflowEngine.workflows.clear();
        WorkflowEngine.corrToWf.clear();
        WorkflowEngine.isAgent = id -> false;    // no kernel in these tests
        WorkflowEngine.authorize = (who, dag) -> null;
        return new ByteArrayOutputStream();
    }

    /** Simulates an engine restart on the same database; returns the new process' output. */
    static ByteArrayOutputStream restart(Predicate<String> idempotent) {
        WorkflowEngine.workflows.clear();
        WorkflowEngine.corrToWf.clear();
        var out = new ByteArrayOutputStream();
        WorkflowEngine.recover(out, idempotent);
        return out;
    }

    /** Submits a DAG like the agent does; returns its workflowId. */
    static String submit(String dag, ByteArrayOutputStream bus) throws Exception {
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.submit",
                "{\"name\":\"system.workflow.submit\",\"input\":{\"dag\":" + dag + "}}", "agent", "sub", "s1")), bus);
        return WorkflowEngine.store.statuses().keySet().iterator().next();
    }

    /** Answers a task invoke the way a tool would. */
    static void answer(JsonNode invoke, String result, ByteArrayOutputStream bus) throws Exception {
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.result",
                KernelEvent.MAPPER.writeValueAsString(java.util.Map.of("result", result)),
                "tool", invoke.path("correlationId").asText(), "s1")), bus);
    }

    static String status(String wf) throws Exception { return WorkflowEngine.store.status(wf).orElse("?"); }

    // ── Captured output ───────────────────────────────────────────────────────

    static List<JsonNode> events(ByteArrayOutputStream bus) throws Exception {
        var in = new ByteArrayInputStream(bus.toByteArray());
        var list = new ArrayList<JsonNode>();
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) list.add(KernelEvent.MAPPER.readTree(f));
        return list;
    }

    /** The last capability.invoke for {@code capability}, or null. */
    static JsonNode invokeOf(ByteArrayOutputStream bus, String capability) throws Exception {
        JsonNode last = null;
        for (JsonNode e : events(bus))
            if (e.path("type").asText().equals("capability.invoke")
                    && KernelEvent.MAPPER.readTree(e.path("payload").asText()).path("name").asText().equals(capability))
                last = e;
        return last;
    }

    static String published(ByteArrayOutputStream bus, String type) throws Exception {
        return events(bus).stream().filter(e -> e.path("type").asText().equals(type))
                .map(e -> e.path("payload").asText()).findFirst().orElse(null);
    }

    /** correlationId of the first {@code type} event with that correlationId, or null. */
    static String published(ByteArrayOutputStream bus, String type, String corrId) throws Exception {
        return events(bus).stream()
                .filter(e -> e.path("type").asText().equals(type) && e.path("correlationId").asText().equals(corrId))
                .map(e -> e.path("correlationId").asText()).findFirst().orElse(null);
    }

    static String json(KernelEvent e) throws Exception { return KernelEvent.MAPPER.writeValueAsString(e); }

    // ── Helpers ───────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
