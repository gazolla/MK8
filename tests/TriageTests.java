///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/system/triage/TriagePlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * TriageTests — numbered incidents, what reaches the owner, and the hand-over to the
 * troubleshooter (system/triage). No kernel: the capability calls are stubbed and the notes the
 * triage publishes are read from an in-memory bus.
 *
 * Run from anywhere:   jbang tests/TriageTests.java
 */
public class TriageTests {

    static int passed = 0, failed = 0;
    static final List<String> calls = new ArrayList<>();
    static final List<Object> solverInputs = new ArrayList<>();
    static ByteArrayOutputStream bus;
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 3, 9, 0);

    public static void main(String[] args) throws Exception {
        test("system.error: a numbered notice; repeats count, say nothing", TriageTests::notice);
        test("system.error: its own problems are left to the channel",    TriageTests::ownIgnored);
        test("routine failed: opened, solved, closed ✅ with the outcome",  TriageTests::routineResolved);
        test("outcomes: proposal 💡, needs_owner ⚠️, no answer ⚠️",          TriageTests::outcomes);
        test("budget refused: no troubleshooter, the owner is told",      TriageTests::budgetDenied);
        test("tries per day: the third failure goes to the owner",        TriageTests::triesPerDay);
        test("an agent's own workflow is left to that agent",             TriageTests::agentWorkflowIgnored);
        test("levels: mínimo only what needs the owner; detalhado → progress", TriageTests::levels);
        test("at most maxMessages notes per incident, the closing always", TriageTests::messageLimit);
        test("capabilities: incidents (list, open, #N) and level",        TriageTests::capabilities);
        test("restart: incidents kept, an interrupted one goes to the owner", TriageTests::restart);
        test("suspension: a step and a note on the routine's incident",   TriageTests::suspension);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    static void notice() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        sysError("MCP", "notes failed to start");
        check(notes().equals(List.of("⚠️ #1 MCP: notes failed to start")), "numbered: " + notes());
        sysError("MCP", "notes failed to start");
        sysError("MCP", "notes failed to start");
        check(notes().size() == 1, "a storm is one note: " + notes());
        check(TriagePlugin.find(1).count == 3 && TriagePlugin.queue.isEmpty(), "counted, not sent to the solver");
    }

    static void ownIgnored() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        sysError("triage", "state not saved");
        check(notes().isEmpty() && TriagePlugin.state.incidents.isEmpty(), "nothing: the channel shows it raw");
        sysError("workflow", "routine noticias failed: {send=no conversation}");
        check(notes().isEmpty() && TriagePlugin.state.incidents.isEmpty(), "a routine failure comes as workflow.dag.error");
    }

    static void routineResolved() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nCorrigi o destino da rotina e rodei de novo.");
        routineError("noticias-9h", "{\"send\":\"no conversation for session 123\"}");
        check(notes().equals(List.of("🔧 #1 A rotina noticias-9h falhou: {\"send\":\"no conversation for session 123\"}. Estou cuidando.")),
                "opened: " + notes());
        check(TriagePlugin.find(1).status.equals("na fila"), "queued");
        TriagePlugin.solve(TriagePlugin.queue.take());
        check(calls.equals(List.of("budget.authorize", "agent.troubleshoot")), "budget first: " + calls);
        @SuppressWarnings("unchecked") Map<String, Object> in = (Map<String, Object>) solverInputs.get(0);
        check(in.get("kind").equals("failure") && in.get("source").equals("rotina noticias-9h") && in.get("incident").equals("#1")
                && in.get("error").toString().contains("no conversation") && in.get("progress").equals(false), "input: " + in);
        check(notes().getLast().equals("✅ #1 Resolvido: Corrigi o destino da rotina e rodei de novo."), "closed: " + notes());
        var i = TriagePlugin.find(1);
        check(i.status.equals("resolvido") && i.tries.get("2026-12-03") == 1 && i.steps.size() == 3, "kept: " + i.steps);
        routineError("noticias-9h", "{\"send\":\"no conversation for session 123\"}");
        check(TriagePlugin.find(1).status.equals("na fila") && notes().getLast().startsWith("🔧 #1"), "the same problem later reopens #1");
    }

    static void outcomes() throws Exception {
        for (String[] c : new String[][] {
                {"OUTCOME: proposal\nCrie uma tool X.", "💡 #1 Proposta: Crie uma tool X.", "proposta"},
                {"OUTCOME: needs_owner\nDefina a chave K.", "⚠️ #1 Precisa de você: Defina a chave K.", "precisa de você"},
                {null, "⚠️ #1 Precisa de você: o troubleshooter não respondeu a tempo.", "precisa de você"}}) {
            fresh("{\"allowed\":true}", c[0]);
            routineError("r", "{\"t\":\"x\"}");
            TriagePlugin.solve(TriagePlugin.queue.take());
            check(notes().getLast().equals(c[1]) && TriagePlugin.find(1).status.equals(c[2]), c[2] + ": " + notes());
        }
    }

    static void budgetDenied() throws Exception {
        fresh("{\"allowed\":false,\"reason\":\"incident 10/10\"}", "OUTCOME: resolved\nok");
        routineError("r", "{\"t\":\"x\"}");
        TriagePlugin.solve(TriagePlugin.queue.take());
        check(calls.equals(List.of("budget.authorize")), "no solver: " + calls);
        check(notes().getLast().contains("⚠️ #1 Precisa de você") && notes().getLast().contains("limite diário"), notes().getLast());
    }

    static void triesPerDay() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        for (int k = 0; k < 2; k++) {
            routineError("r", "{\"t\":\"x\"}");
            TriagePlugin.solve(TriagePlugin.queue.take());
        }
        routineError("r", "{\"t\":\"x\"}");
        check(TriagePlugin.queue.isEmpty() && TriagePlugin.find(1).status.equals("precisa de você"), "not queued a third time");
        check(notes().getLast().contains("Já tentei 2 vezes hoje") && notes().getLast().contains("#1"), notes().getLast());
        TriagePlugin.clock = () -> T0.plusDays(1);
        routineError("r", "{\"t\":\"x\"}");
        check(TriagePlugin.queue.size() == 1, "a new day: tries again");
    }

    static void agentWorkflowIgnored() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        TriagePlugin.workflowError(json("{\"workflowId\":\"w1\",\"originAgent\":\"assistant\",\"errors\":{\"t\":\"x\"}}"));
        check(notes().isEmpty() && TriagePlugin.state.incidents.isEmpty(), "its agent tells the owner");
        TriagePlugin.workflowError(json("{\"workflowId\":\"w2\",\"originAgent\":\"\",\"errors\":{\"t\":\"x\"}}"));
        check(notes().getFirst().startsWith("🔧 #1 O workflow w2 falhou"), "nobody's workflow is ours: " + notes());
    }

    static void levels() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        TriagePlugin.level(json("{\"level\":\"minimo\"}"));
        sysError("MCP", "down");
        routineError("r", "{\"t\":\"x\"}");
        TriagePlugin.solve(TriagePlugin.queue.take());
        check(notes().isEmpty(), "mínimo: no notice, no opening, no ✅: " + notes());
        fresh("{\"allowed\":true}", "OUTCOME: needs_owner\nfaça X");
        TriagePlugin.level(json("{\"level\":\"mínimo\"}"));
        routineError("r", "{\"t\":\"x\"}");
        TriagePlugin.solve(TriagePlugin.queue.take());
        check(notes().equals(List.of("⚠️ #1 Precisa de você: faça X")), "mínimo: what needs the owner: " + notes());
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        TriagePlugin.level(json("{\"level\":\"detalhado\"}"));
        routineError("r", "{\"t\":\"x\"}");
        TriagePlugin.solve(TriagePlugin.queue.take());
        @SuppressWarnings("unchecked") Map<String, Object> in = (Map<String, Object>) solverInputs.get(0);
        check(in.get("progress").equals(true), "detalhado: the solver may send progress");
    }

    static void messageLimit() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: needs_owner\nfaça X");
        TriagePlugin.maxMessages = 1;
        try {
            routineError("r", "{\"t\":\"x\"}");
            TriagePlugin.systemError("workflow", "routine r suspended after 3 failed runs");
            check(notes().size() == 1, "over the limit, the suspension note is dropped: " + notes());
            TriagePlugin.solve(TriagePlugin.queue.take());
            check(notes().size() == 2 && notes().getLast().startsWith("⚠️ #1 Precisa de você"), "the closing always: " + notes());
        } finally {
            TriagePlugin.maxMessages = 4;
        }
    }

    static void capabilities() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        sysError("MCP", "down");
        routineError("r", "{\"t\":\"x\"}");
        JsonNode all = KernelEventJson(TriagePlugin.incidents(json("{}")));
        check(all.path("incidents").size() == 2 && all.path("incidents").get(0).path("id").asText().equals("#2"), "newest first: " + all);
        JsonNode open = KernelEventJson(TriagePlugin.incidents(json("{\"open\":true}")));
        check(open.path("incidents").size() == 1 && open.path("incidents").get(0).path("status").asText().equals("na fila"), "open: " + open);
        JsonNode one = KernelEventJson(TriagePlugin.incidents(json("{\"id\":\"#2\"}")));
        check(one.path("title").asText().equals("A rotina r falhou") && one.path("steps").size() == 1, "#2: " + one);
        try { TriagePlugin.incidents(json("{\"id\":\"#99\"}")); check(false, "unknown id must fail"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("#99"), e.getMessage()); }
        try { TriagePlugin.level(json("{\"level\":\"tudo\"}")); check(false, "bad level must fail"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("detalhado"), e.getMessage()); }
        check(KernelEventJson(TriagePlugin.level(json("{}"))).path("level").asText().equals("normal"), "read");
    }

    static void restart() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        routineError("r", "{\"t\":\"x\"}");
        TriagePlugin.find(1).status = "tentando";
        TriagePlugin.save();
        TriagePlugin.load();
        var i = TriagePlugin.find(1);
        check(i != null && i.status.equals("precisa de você") && i.steps.getLast().contains("reinício"), "interrupted: " + (i == null ? null : i.steps));
        sysError("MCP", "down");
        check(TriagePlugin.find(2) != null, "numbering goes on after a restart");
        TriagePlugin.clock = () -> T0.plusDays(8);
        TriagePlugin.load();
        check(TriagePlugin.state.incidents.isEmpty(), "older than keepDays: dropped");
    }

    static void suspension() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        routineError("r", "{\"t\":\"x\"}");
        TriagePlugin.systemError("workflow", "routine r suspended after 3 failed runs — save it again to resume");
        check(TriagePlugin.find(1).steps.getLast().contains("suspensa") && notes().getLast().startsWith("⏸️ #1 A rotina r foi suspensa"), notes().toString());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** A fresh state file, clock at T0; budget.authorize answers authResult, the solver solverText (null = timeout). */
    static void fresh(String authResult, String solverText) throws Exception {
        calls.clear();
        solverInputs.clear();
        TriagePlugin.queue.clear();
        TriagePlugin.clock = () -> T0;
        TriagePlugin.stateFile = Files.createTempDirectory("mk8triage").resolve("triage.json");
        TriagePlugin.load();
        bus = new ByteArrayOutputStream();
        TriagePlugin.bus = bus;
        TriagePlugin.invoker = (cap, in, t) -> {
            calls.add(cap);
            if (cap.equals("budget.authorize")) return new KernelClient.Reply("capability.result", "{\"result\":" + authResult + "}");
            solverInputs.add(in);
            return solverText == null ? null : new KernelClient.Reply("capability.result",
                    KernelEvent.MAPPER.writeValueAsString(Map.of("result", solverText)));
        };
    }

    static void sysError(String source, String message) throws Exception { TriagePlugin.systemError(source, message); }

    static void routineError(String routine, String errors) throws Exception {
        TriagePlugin.workflowError(json("{\"workflowId\":\"wf\",\"originAgent\":\"\",\"routine\":\"" + routine
                + "\",\"owner\":\"assistant\",\"status\":\"ERROR\",\"errors\":" + errors + "}"));
    }

    /** The owner.notify texts published so far. */
    static List<String> notes() throws Exception {
        List<String> out = new ArrayList<>();
        var in = new ByteArrayInputStream(bus.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().equals("owner.notify")) {
                JsonNode p = KernelEvent.MAPPER.readTree(e.path("payload").asText());
                check(p.path("icon").asText("x").isEmpty(), "the note brings its own icon");
                out.add(p.path("text").asText());
            }
        }
        return out;
    }

    static JsonNode json(String s) throws Exception { return KernelEvent.MAPPER.readTree(s); }

    static JsonNode KernelEventJson(Object o) { return KernelEvent.MAPPER.valueToTree(o); }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
