///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/system/workflow/WorkflowEngine.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
        test("retry: an outcome unknown repeats only idempotent work",        WorkflowTests::unknownOutcome);
        test("cancel: system.workflow.cancel skips pending tasks",            WorkflowTests::cancelCapability);
        test("status: survives a restart",                                    WorkflowTests::statusSurvivesRestart);
        test("voice: agent-submitted DAG is announced to the agent, not the chat", WorkflowTests::agentOriginNoChat);
        test("voice: non-agent submitter still gets a chat.response",         WorkflowTests::nonAgentOriginChats);
        test("store: a second engine on the same database is refused",       WorkflowTests::secondEngineRefused);
        test("budget: a refused DAG starts nothing and tells the caller why", WorkflowTests::budgetRefuses);
        test("status: one workflow comes with its task outputs",             WorkflowTests::statusWithOutputs);
        test("budget: the approval id and DAG reach the gate",               WorkflowTests::approvalPassedOn);
        test("lease: a DAG writing a held file waits, then runs",            WorkflowTests::leaseQueues);
        test("lease: queued workflows survive a restart",                    WorkflowTests::leaseSurvivesRestart);
        test("lease: resources are inferred and normalized",                 WorkflowTests::resourceInference);
        test("patterns: a sequence done 3 times is reported, once",         WorkflowTests::repeatedPatterns);
        test("submit: a capability with no provider refuses the DAG",       WorkflowTests::unprovidedCapability);
        test("routine: runs at its time as its owner, silently, once a day",  WorkflowTests::routineDaily);
        test("routine: save is validated and owned",                          WorkflowTests::routineValidation);
        test("routine: refused runs count, 3 in a row suspend it",            WorkflowTests::routineSuspended);
        test("routine: never twice at once, survives a restart, no pattern", WorkflowTests::routineRunning);
        test("routine: a failed run is told to the owner (log.error), with the reason", WorkflowTests::routineFailureTold);
        test("routine: onceAt runs once at its time, then is deleted; validated", WorkflowTests::routineOnce);
        test("routine: a manager fixes someone's routine and it keeps its owner", WorkflowTests::routineManagerFix);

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

    /** The provider fell with the e-mail in hand: maybe sent. Only a capability safe to repeat is repeated. */
    static void unknownOutcome() throws Exception {
        String retry = CHAIN.formatted(",\"onFailure\":{\"action\":\"retryTask\",\"maxAttempts\":2}");
        for (boolean safe : new boolean[]{false, true}) {
            var bus = freshEngine();
            WorkflowEngine.idempotent = () -> cap -> safe;
            String wf = submit(retry, bus);
            answer(invokeOf(bus, "tool.fetch"), "fetched", bus);
            String first = invokeOf(bus, "tool.mail").path("correlationId").asText();
            fail(first, "{\"reason\":\"provider mail disconnected before answering\",\"outcome\":\"unknown\"}", bus);
            boolean again = !invokeOf(bus, "tool.mail").path("correlationId").asText().equals(first);
            check(again == safe, "repeated=" + again + " for idempotent=" + safe);
            if (!safe) {
                check(!status(wf).equals("RUNNING"), "the workflow ends, got " + status(wf));
                check(published(bus, "workflow.dag.error").contains("before answering"), "and says why");
            }
        }
        var bus = freshEngine();                                 // an ordinary error is retried as before
        WorkflowEngine.idempotent = () -> cap -> false;
        submit(retry, bus);
        answer(invokeOf(bus, "tool.fetch"), "fetched", bus);
        String first = invokeOf(bus, "tool.mail").path("correlationId").asText();
        fail(first, "{\"reason\":\"smtp refused\"}", bus);
        check(!invokeOf(bus, "tool.mail").path("correlationId").asText().equals(first), "a known failure is retried");
    }

    static void fail(String corrId, String payload, ByteArrayOutputStream bus) throws Exception {
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.error", payload, "kernel", corrId, "s1")), bus);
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
        var bus = freshEngine();   // isAgent → false (e.g. launcher/Dev.java submitted it)
        submit("{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.fetch\"}]}", bus);
        answer(invokeOf(bus, "tool.fetch"), "ok", bus);
        check(published(bus, "workflow.dag.result") != null, "outcome event published");
        check(published(bus, "chat.response") != null, "chat.response fallback for a non-agent submitter");
    }

    static void budgetRefuses() throws Exception {
        var bus = freshEngine();
        List<String> asked = new ArrayList<>();
        WorkflowEngine.authorize = (who, dag, approval) -> { asked.add(who + ":" + dag.get("tasks").size()); return "daily workflow limit reached (4/4)"; };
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

    static void approvalPassedOn() throws Exception {
        var bus = freshEngine();
        List<String> seen = new ArrayList<>();
        WorkflowEngine.authorize = (who, dag, approval) -> { seen.add(who + ":" + approval + ":" + dag.get("tasks").size()); return null; };
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.submit",
                "{\"input\":{\"approvalId\":\"ab12cd34\",\"dag\":{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.email.send\"}]}}}",
                "steward", "sub-a", "s1")), bus);
        check(seen.equals(List.of("steward:ab12cd34:1")), "gate saw subject, approval and DAG: " + seen);
        check(invokeOf(bus, "tool.email.send") != null, "approved DAG runs");
    }

    static final String WRITE = "{\"tasks\":[{\"id\":\"w\",\"capability\":\"tool.filesystem.op\",\"input\":{\"op\":\"write\",\"path\":\"%s\",\"content\":\"%s\"}}]}";

    static void leaseQueues() throws Exception {
        var bus = freshEngine();
        submitAs(WRITE.formatted("posts/post-4.md", "A"), "s-a", bus);
        submitAs(WRITE.formatted("./workspace/Posts/post-4.md", "B"), "s-b", bus);
        submitAs(WRITE.formatted("posts/other.md", "C"), "s-c", bus);
        List<String> started = writes(bus);
        check(started.equals(List.of("A", "C")), "B waits for A, C (other file) runs: " + started);
        JsonNode a = KernelEvent.MAPPER.readTree(firstWrite(bus, "A").path("payload").asText());
        check(a.path("onBehalfOf").asText().equals("steward"), "the task runs on behalf of the submitter: " + a);
        check(WorkflowEngine.store.statuses().containsValue("WAITING"), "B stored as WAITING");
        String queued = events(bus).stream().filter(e -> e.path("correlationId").asText().equals("s-b"))
                .map(e -> e.path("payload").asText()).findFirst().orElse("");
        check(queued.contains("queued") && queued.contains("posts/post-4.md"), "caller told it is queued: " + queued);
        answer(firstWrite(bus, "A"), "written", bus);
        check(writes(bus).equals(List.of("A", "C", "B")), "B starts once A finishes: " + writes(bus));
    }

    static void leaseSurvivesRestart() throws Exception {
        var bus = freshEngine();
        submitAs(WRITE.formatted("report.md", "A"), "s-a", bus);
        submitAs(WRITE.formatted("report.md", "B"), "s-b", bus);
        JsonNode a = firstWrite(bus, "A");
        WorkflowEngine.held.clear();
        var after = restart(cap -> false);               // A was in flight: fails (not idempotent), frees the file
        check(writes(after).contains("B"), "B started after the restart once A ended: " + writes(after));
        check(!WorkflowEngine.store.statuses().containsValue("WAITING"), "nothing left waiting");
    }

    static void resourceInference() throws Exception {
        JsonNode dag = KernelEvent.MAPPER.readTree("""
                {"resources":["Shared/INDEX.md"],"tasks":[
                  {"id":"a","capability":"agent.write","input":{"topic":"x","filename":"workspace\\\\Draft.md"}},
                  {"id":"b","capability":"tool.browser.fetch","input":{"url":"http://x","dest":"img/a.png"}},
                  {"id":"c","capability":"tool.filesystem.op","input":{"op":"write","path":"{{a.output.result}}"}},
                  {"id":"d","capability":"agent.research","input":{"query":"java"}}]}""");
        var res = WorkflowEngine.resources(dag);
        check(res.equals(new java.util.TreeSet<>(List.of("shared/index.md", "draft.md", "img/a.png"))), "resources: " + res);
        check(WorkflowEngine.resources(KernelEvent.MAPPER.readTree("{\"tasks\":[{\"id\":\"r\",\"capability\":\"agent.research\"}]}")).isEmpty(),
                "a read-only DAG holds nothing");
    }

    static void submitAs(String dag, String corr, ByteArrayOutputStream bus) throws Exception {
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.submit",
                "{\"input\":{\"dag\":" + dag + "}}", "steward", corr, "s1")), bus);
    }

    /** content of every filesystem write dispatched, in order. */
    static List<String> writes(ByteArrayOutputStream bus) throws Exception {
        List<String> list = new ArrayList<>();
        for (JsonNode e : events(bus))
            if (e.path("type").asText().equals("capability.invoke")) {
                JsonNode p = KernelEvent.MAPPER.readTree(e.path("payload").asText());
                if (p.path("name").asText().equals("tool.filesystem.op")) list.add(p.path("input").path("content").asText());
            }
        return list;
    }

    static JsonNode firstWrite(ByteArrayOutputStream bus, String content) throws Exception {
        for (JsonNode e : events(bus))
            if (e.path("type").asText().equals("capability.invoke")
                    && KernelEvent.MAPPER.readTree(e.path("payload").asText()).path("input").path("content").asText().equals(content))
                return e;
        throw new AssertionError("no write of " + content);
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

    static void repeatedPatterns() throws Exception {
        var bus = freshEngine();
        String report = "{\"tasks\":[{\"id\":\"q\",\"capability\":\"tool.crypto.quote\",\"input\":{\"coin\":\"%s\"}},"
                + "{\"id\":\"w\",\"capability\":\"agent.write\",\"dependsOn\":[\"q\"]}]}";
        var store = WorkflowEngine.store;
        for (int i = 0; i < 3; i++)
            store.createWorkflow("wf-r" + i, "c" + i, "s1", i == 2 ? "assistant" : "steward", "DONE", report.formatted("btc" + i), List.of("q", "w"));
        store.createWorkflow("wf-e", "ce", "s1", "steward", "ERROR", report.formatted("x"), List.of("q", "w"));      // failed: not counted
        for (int i = 0; i < 4; i++)                                                                                  // one task: not a pattern
            store.createWorkflow("wf-s" + i, "cs" + i, "s1", "steward", "DONE", "{\"tasks\":[{\"id\":\"r\",\"capability\":\"agent.research\"}]}", List.of("r"));
        store.createWorkflow("wf-o", "co", "s1", "steward", "DONE",
                "{\"tasks\":[{\"id\":\"r\",\"capability\":\"agent.research\"},{\"id\":\"w\",\"capability\":\"agent.write\"}]}", List.of("r", "w"));

        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.patterns",
                "{\"name\":\"system.workflow.patterns\",\"input\":{}}", "steward", "pat", "s1")), bus);
        JsonNode list = KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(events(bus).stream()
                .filter(e -> "pat".equals(e.path("correlationId").asText())).findFirst().orElseThrow()
                .path("payload").asText()).path("result").asText());
        check(list.size() == 1, "only the 2-task sequence done 3 times: " + list);
        JsonNode p = list.get(0);
        check(p.path("signature").asText().equals("tool.crypto.quote -> agent.write") && p.path("count").asInt() == 3, "signature and count: " + p);
        check(p.path("submitters").toString().contains("assistant") && p.path("submitters").toString().contains("steward"), "any submitter counts: " + p);
        check(p.path("exampleDag").toString().contains("btc2"), "the latest DAG is the example: " + p);

        check(WorkflowEngine.patterns(store.done(), "steward", 3).isEmpty(), "only 2 by the steward alone");
        check(WorkflowEngine.patterns(store.done(), "steward", 2).size() == 1, "minCount lowers the bar");
    }

    // ── Engine driving ────────────────────────────────────────────────────────

    /** Clean in-memory state and a new database file. */
    static ByteArrayOutputStream freshEngine() throws Exception {
        if (WorkflowEngine.store != null) WorkflowEngine.store.close();
        WorkflowEngine.store = WorkflowStore.open(Files.createTempDirectory("mk8wf").resolve("workflows.db"));
        WorkflowEngine.workflows.clear();
        WorkflowEngine.corrToWf.clear();
        WorkflowEngine.isAgent = id -> false;    // no kernel in these tests
        WorkflowEngine.authorize = (who, dag, approval) -> null;
        WorkflowEngine.held.clear();
        WorkflowEngine.providers = dag -> null;
        WorkflowEngine.clock = () -> NOON.minusHours(5);         // 07:00
        WorkflowEngine.routineManagers = java.util.Set.of("assistant");
        WorkflowEngine.maxFailures = 3;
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

    // ── Routines ──────────────────────────────────────────────────────────────

    static final java.time.LocalDateTime NOON = java.time.LocalDateTime.parse("2026-12-03T12:00");
    static final String QUOTE = "{\"tasks\":[{\"id\":\"q\",\"capability\":\"tool.crypto.quote\",\"input\":{\"coin\":\"btc\"}},"
            + "{\"id\":\"w\",\"capability\":\"tool.filesystem.op\",\"dependsOn\":[\"q\"],"
            + "\"input\":{\"op\":\"append\",\"path\":\"blog/obs.csv\",\"content\":\"{{now}};btc;{{q.output.result}}\"}}]}";

    static void routineDaily() throws Exception {
        var bus = freshEngine();
        JsonNode saved = routineCall("save", "steward", "{\"name\":\"blog-btc\",\"at\":\"08:00\",\"dag\":" + QUOTE + "}", bus);
        check(saved.path("nextRun").asText().equals("2026-12-03T08:00"), "next run today 08:00: " + saved);
        WorkflowEngine.clock = () -> NOON.minusHours(4).minusMinutes(1);
        check(WorkflowEngine.runDue(bus).isEmpty(), "07:59: not yet");
        WorkflowEngine.clock = () -> NOON.minusHours(4);
        check(WorkflowEngine.runDue(bus).equals(List.of("blog-btc")), "08:00: runs");
        JsonNode inv = invokeOf(bus, "tool.crypto.quote");
        check(inv != null && KernelEvent.MAPPER.readTree(inv.path("payload").asText()).path("onBehalfOf").asText().equals("steward"),
                "the task runs for the owner");
        answer(inv, "btc 100", bus);
        JsonNode append = invokeOf(bus, "tool.filesystem.op");
        String line = KernelEvent.MAPPER.readTree(append.path("payload").asText()).path("input").path("content").asText();
        check(line.equals("2026-12-03T08:00;btc;btc 100"), "{{now}} dates the line: " + line);
        answer(append, "appended", bus);
        JsonNode result = KernelEvent.MAPPER.readTree(published(bus, "workflow.dag.result"));
        check(result.path("routine").asText().equals("blog-btc") && result.path("owner").asText().equals("steward")
                && result.path("originAgent").asText().isEmpty(), "announced as a routine, waking no agent: " + result);
        check(published(bus, "chat.response") == null, "silent");
        JsonNode r = routineCall("list", "steward", "{}", bus).get(0);
        check(r.path("lastStatus").asText().equals("DONE") && r.path("lastRun").asText().equals("2026-12-03T08:00")
                && r.path("nextRun").asText().equals("2026-12-04T08:00"), "outcome kept, next run tomorrow: " + r);
        WorkflowEngine.clock = () -> NOON.plusHours(10);
        check(WorkflowEngine.runDue(bus).isEmpty(), "once a day");
        WorkflowEngine.clock = () -> NOON.plusHours(20);
        check(WorkflowEngine.runDue(bus).equals(List.of("blog-btc")), "next day 08:00 runs again");
    }

    /** Nobody waits on a routine's result, so a failed run must reach the owner (log.error → system.error). */
    static void routineFailureTold() throws Exception {
        var bus = freshEngine();
        Log.configure("workflow", bus);
        try {
            routineCall("save", "steward", "{\"name\":\"blog-btc\",\"at\":\"08:00\",\"dag\":" + QUOTE + "}", bus);
            WorkflowEngine.clock = () -> NOON.minusHours(4);
            WorkflowEngine.runDue(bus);
            JsonNode inv = invokeOf(bus, "tool.crypto.quote");
            WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.error",
                    "{\"reason\":\"no conversation for session 123456789\"}", "tool", inv.path("correlationId").asText(), "s1")), bus);
            List<String> errors = events(bus).stream().filter(e -> e.path("type").asText().equals("log.error"))
                    .map(e -> e.path("payload").asText()).toList();
            check(errors.size() == 1 && errors.get(0).contains("routine blog-btc failed") && errors.get(0).contains("no conversation for session 123456789"),
                    "one error with the reason: " + errors);
        } finally {
            Log.configure("workflow", null);
        }
    }

    /** A reminder: one run at a date-time, deleted when it ran DONE; a failed one stays, never re-runs. */
    static void routineOnce() throws Exception {
        var bus = freshEngine();                                       // clock 07:00 on 2026-12-03
        check(routineError("save", "assistant", "{\"name\":\"pao\",\"onceAt\":\"2026-12-03T06:00\",\"dag\":" + QUOTE + "}", bus).contains("in the past"), "past refused");
        check(routineError("save", "assistant", "{\"name\":\"pao\",\"onceAt\":\"amanhã\",\"dag\":" + QUOTE + "}", bus).contains("YYYY-MM-DDTHH:MM"), "format");
        check(routineError("save", "assistant", "{\"name\":\"pao\",\"at\":\"07:02\",\"onceAt\":\"2026-12-03T07:02\",\"dag\":" + QUOTE + "}", bus).contains("exactly one schedule"), "one schedule");
        JsonNode saved = routineCall("save", "assistant", "{\"name\":\"pao\",\"onceAt\":\"2026-12-03T07:02\",\"dag\":" + QUOTE + "}", bus);
        check(saved.path("schedule").asText().equals("once at 2026-12-03T07:02") && saved.path("nextRun").asText().equals("2026-12-03T07:02"), "saved: " + saved);
        WorkflowEngine.clock = () -> NOON.minusHours(5).plusMinutes(1);
        check(WorkflowEngine.runDue(bus).isEmpty(), "07:01: not yet");
        WorkflowEngine.clock = () -> NOON.minusHours(5).plusMinutes(2);
        check(WorkflowEngine.runDue(bus).equals(List.of("pao")), "07:02: runs");
        answer(invokeOf(bus, "tool.crypto.quote"), "btc 1", bus);
        answer(invokeOf(bus, "tool.filesystem.op"), "ok", bus);
        check(routineCall("list", "x", "{}", bus).isEmpty(), "deleted after it ran DONE");

        routineCall("save", "assistant", "{\"name\":\"pao\",\"onceAt\":\"2026-12-03T07:05\",\"dag\":" + QUOTE + "}", bus);
        WorkflowEngine.clock = () -> NOON.minusHours(5).plusMinutes(5);
        WorkflowEngine.runDue(bus);
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.error", "{\"reason\":\"down\"}",
                "tool", invokeOf(bus, "tool.crypto.quote").path("correlationId").asText(), "s1")), bus);
        JsonNode r = routineCall("list", "x", "{}", bus).get(0);
        check(r.path("lastStatus").asText().equals("ERROR") && r.path("nextRun").asText().equals("never (ran once)"), "a failed one stays, not re-run: " + r);
        WorkflowEngine.clock = () -> NOON;
        check(WorkflowEngine.runDue(bus).isEmpty(), "never runs again");
    }

    static void routineManagerFix() throws Exception {
        var bus = freshEngine();                                          // managers: assistant
        routineCall("save", "steward", "{\"name\":\"blog-btc\",\"at\":\"08:00\",\"dag\":" + QUOTE + "}", bus);
        check(routineError("save", "writer", "{\"name\":\"blog-btc\",\"at\":\"09:00\",\"dag\":" + QUOTE + "}", bus).contains("belongs to steward"), "others still refused");
        routineCall("save", "assistant", "{\"name\":\"blog-btc\",\"at\":\"09:00\",\"dag\":" + QUOTE + "}", bus);
        JsonNode r = routineCall("list", "x", "{}", bus).get(0);
        check(r.path("owner").asText().equals("steward") && r.path("schedule").asText().equals("daily at 09:00"), "fixed, owner kept: " + r);
    }

    static void routineValidation() throws Exception {
        var bus = freshEngine();
        String[][] bad = {
                {"{\"name\":\"Blog BTC\",\"at\":\"08:00\",\"dag\":" + QUOTE + "}", "name must be"},
                {"{\"name\":\"blog-btc\",\"dag\":" + QUOTE + "}", "exactly one schedule"},
                {"{\"name\":\"blog-btc\",\"at\":\"08:00\",\"everyHours\":6,\"dag\":" + QUOTE + "}", "exactly one schedule"},
                {"{\"name\":\"blog-btc\",\"at\":\"25:00\",\"dag\":" + QUOTE + "}", "HH:MM"},
                {"{\"name\":\"blog-btc\",\"everyHours\":200,\"dag\":" + QUOTE + "}", "1-168"},
                {"{\"name\":\"blog-btc\",\"at\":\"08:00\",\"dag\":{\"tasks\":[]}}", "tasks"},
                {"{\"name\":\"blog-btc\",\"at\":\"08:00\",\"dag\":" + CHAIN.formatted(",\"dependsOn\":[\"t3\"]").replace("\"dependsOn\":[\"t1\"],\"dependsOn\"", "\"dependsOn\"") + "}", "cycle"}};
        for (String[] b : bad) {
            String err = routineError("save", "steward", b[0], bus);
            check(err != null && err.contains(b[1]), b[1] + ": " + err);
        }
        WorkflowEngine.providers = dag -> "no provider for tool.crypto.quote";
        check(routineError("save", "steward", "{\"name\":\"blog-btc\",\"at\":\"08:00\",\"dag\":" + QUOTE + "}", bus).contains("no provider"),
                "a capability that does not exist");
        WorkflowEngine.providers = dag -> null;
        routineCall("save", "steward", "{\"name\":\"blog-btc\",\"everyHours\":6,\"dag\":" + QUOTE + "}", bus);
        check(routineError("save", "writer", "{\"name\":\"blog-btc\",\"at\":\"09:00\",\"dag\":" + QUOTE + "}", bus).contains("belongs to steward"),
                "another plugin cannot replace it");
        check(routineError("delete", "writer", "{\"name\":\"blog-btc\"}", bus).contains("belongs to steward"), "nor delete it");
        check(routineError("run", "nobody", "{\"name\":\"nada\"}", bus).contains("no routine named"), "unknown name");
        routineCall("save", "steward", "{\"name\":\"blog-btc\",\"at\":\"09:00\",\"dag\":" + QUOTE + "}", bus);
        check(routineCall("list", "x", "{\"owner\":\"steward\"}", bus).get(0).path("schedule").asText().equals("daily at 09:00"), "replaced by its owner");
        check(routineCall("delete", "assistant", "{\"name\":\"blog-btc\"}", bus).path("deleted").asText().equals("blog-btc"), "a manager deletes it");
        check(routineCall("list", "x", "{}", bus).isEmpty(), "gone");
    }

    static void routineSuspended() throws Exception {
        var bus = freshEngine();
        WorkflowEngine.authorize = (who, dag, approval) -> who.equals("steward") && approval == null ? "daily workflow limit reached (4/4)" : "wrong subject";
        routineCall("save", "steward", "{\"name\":\"blog-btc\",\"everyHours\":1,\"dag\":" + QUOTE + "}", bus);
        check(routineError("run", "steward", "{\"name\":\"blog-btc\"}", bus).contains("budget: daily workflow limit"), "the refusal is told");
        for (int h = 1; h <= 3; h++) {
            int hh = h;
            WorkflowEngine.clock = () -> NOON.minusHours(5).plusHours(hh);
            WorkflowEngine.runDue(bus);
        }
        JsonNode r = routineCall("list", "x", "{}", bus).get(0);
        check(r.path("suspended").asBoolean() && r.path("failures").asInt() == 3 && r.path("lastStatus").asText().equals("REFUSED")
                && r.path("nextRun").asText().equals("suspended"), "suspended after 3 in a row: " + r);
        WorkflowEngine.clock = () -> NOON.plusHours(5);
        check(WorkflowEngine.runDue(bus).isEmpty(), "a suspended routine does not run");
        check(invokeOf(bus, "tool.crypto.quote") == null, "nothing was dispatched");
        WorkflowEngine.authorize = (who, dag, approval) -> null;
        routineCall("save", "steward", "{\"name\":\"blog-btc\",\"everyHours\":1,\"dag\":" + QUOTE + "}", bus);
        check(WorkflowEngine.runDue(bus).equals(List.of("blog-btc")), "saving it again resumes it");
    }

    static void routineRunning() throws Exception {
        var bus = freshEngine();
        routineCall("save", "steward", "{\"name\":\"blog-btc\",\"everyHours\":1,\"dag\":" + QUOTE + "}", bus);
        String wf = routineCall("run", "steward", "{\"name\":\"blog-btc\"}", bus).path("workflowId").asText();
        check(!wf.isEmpty() && status(wf).equals("RUNNING"), "run now starts a workflow");
        WorkflowEngine.clock = () -> NOON.plusHours(5);
        check(WorkflowEngine.runDue(bus).isEmpty(), "due, but the last run is still running");
        check(routineError("run", "steward", "{\"name\":\"blog-btc\"}", bus).contains("still running"), "nor by hand");
        var after = restart(c -> c.equals("tool.crypto.quote"));
        answer(invokeOf(after, "tool.crypto.quote"), "btc 1", after);
        answer(invokeOf(after, "tool.filesystem.op"), "appended", after);
        check(KernelEvent.MAPPER.readTree(published(after, "workflow.dag.result")).path("routine").asText().equals("blog-btc"),
                "a recovered run is still the routine's");
        check(routineCall("list", "x", "{}", after).get(0).path("lastStatus").asText().equals("DONE"), "and its outcome is kept");
        for (int i = 0; i < 3; i++) {
            int n = WorkflowEngine.store.done().size();
            WorkflowEngine.clock = () -> NOON.plusHours(10 + n);
            WorkflowEngine.runDue(after);
            answer(invokeOf(after, "tool.crypto.quote"), "btc", after);
            answer(invokeOf(after, "tool.filesystem.op"), "ok", after);
        }
        check(WorkflowEngine.store.done().size() == 4, "4 runs done: " + WorkflowEngine.store.done().size());
        check(WorkflowEngine.patterns(WorkflowEngine.store.done(), "", 2).isEmpty(), "a routine's runs are not a pattern");
    }

    /** Invokes system.workflow.routine.{op} as {@code source}; the parsed result (fails the test on an error). */
    static JsonNode routineCall(String op, String source, String input, ByteArrayOutputStream bus) throws Exception {
        JsonNode e = routineReply(op, source, input, bus);
        check(e.path("type").asText().equals("capability.result"), op + " answered: " + e);
        return KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(e.path("payload").asText()).path("result").asText());
    }

    /** The error reason of system.workflow.routine.{op}, or null when it succeeded. */
    static String routineError(String op, String source, String input, ByteArrayOutputStream bus) throws Exception {
        JsonNode e = routineReply(op, source, input, bus);
        return e.path("type").asText().equals("capability.error")
                ? KernelEvent.MAPPER.readTree(e.path("payload").asText()).path("reason").asText() : null;
    }

    static JsonNode routineReply(String op, String source, String input, ByteArrayOutputStream bus) throws Exception {
        String corr = "r-" + UUID.randomUUID();
        WorkflowEngine.handle(json(KernelEvent.withCorrelation("capability.system.workflow.routine." + op,
                "{\"name\":\"system.workflow.routine." + op + "\",\"input\":" + input + "}", source, corr, null)), bus);
        return events(bus).stream().filter(e -> corr.equals(e.path("correlationId").asText())).findFirst().orElseThrow();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void unprovidedCapability() throws Exception {
        JsonNode dag = KernelEvent.MAPPER.readTree("""
                {"tasks":[{"id":"a","capability":"agent.research","input":{}},
                          {"id":"b","capability":"tool.fx.rate","input":{}},
                          {"id":"c","capability":"tool.flights.search","input":{}}]}""");
        String r = WorkflowEngine.unprovided(dag, java.util.Set.of("agent.research"));
        check(r != null && r.startsWith("no provider for tool.flights.search, tool.fx.rate"), "names what is missing: " + r);
        check(WorkflowEngine.unprovided(dag, java.util.Set.of("agent.research", "tool.fx.rate", "tool.flights.search")) == null,
                "all in the catalog: admitted");
    }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
