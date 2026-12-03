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
    static final java.nio.file.Path RUNBOOK = Files.exists(java.nio.file.Path.of("projects/Kiwi/system/triage/runbook.json"))
            ? java.nio.file.Path.of("projects/Kiwi/system/triage/runbook.json") : Workspace.PROJECT_ROOT.resolve("system/triage/runbook.json");

    public static void main(String[] args) throws Exception {
        test("system.error, unknown: the troubleshooter; a storm is one incident", TriageTests::notice);
        test("runbook owner: the exact step, once; no troubleshooter",    TriageTests::runbookOwner);
        test("runbook wait: silent until it repeats waitRepeats times",   TriageTests::runbookWait);
        test("plugin down: the end of its log decides (runbook or solver)", TriageTests::pluginDown);
        test("tries spent: the owner is told once, repeats only count",   TriageTests::triesSpentQuiet);
        test("mask: tokens, keys, e-mails and long ids",                  TriageTests::masking);
        test("system.logs.tail: own log, system.log fallback, limits",    TriageTests::logsTail);
        test("system.triage.restart: the kernel's restart, rate limited", TriageTests::restartPlugin);
        test("catch-up: errors logged before it connected, once",        TriageTests::catchUp);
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
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nReiniciei o MCP.");
        sysError("MCP", "notes failed to start");
        check(notes().equals(List.of("🔧 #1 MCP: notes failed to start. Estou cuidando.")), "numbered: " + notes());
        sysError("MCP", "notes failed to start");
        sysError("MCP", "notes failed to start");
        check(notes().size() == 1, "a storm is one note: " + notes());
        check(TriagePlugin.find(1).count == 3 && TriagePlugin.queue.size() == 1, "counted, sent to the solver once");
        TriagePlugin.solve(TriagePlugin.queue.take());
        @SuppressWarnings("unchecked") Map<String, Object> in = (Map<String, Object>) solverInputs.get(0);
        check(in.get("kind").equals("incident") && in.get("source").equals("MCP") && in.get("goal").toString().contains("MCP"), "input: " + in);
        check(notes().getLast().equals("✅ #1 Resolvido: Reiniciei o MCP."), notes().getLast());
    }

    static void runbookOwner() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        sysError("researcher", "Error: environment variable OPENROUTER_API_KEY is not set");
        check(notes().equals(List.of("⚠️ #1 Precisa de você: falta a variável OPENROUTER_API_KEY. Defina OPENROUTER_API_KEY no .env "
                + "(ou onde o Kiwi é iniciado) e reinicie o Kiwi. (researcher)")), "the step: " + notes());
        check(TriagePlugin.queue.isEmpty() && TriagePlugin.find(1).status.equals("precisa de você"), "no solver");
        sysError("researcher", "Error: environment variable OPENROUTER_API_KEY is not set");
        check(notes().size() == 1 && TriagePlugin.find(1).count == 2, "told once a day");
        sysError("telegram", "Telegram says another program is reading this bot (409 Conflict: terminated by other getUpdates request)");
        check(notes().getLast().startsWith("⚠️ #2 Precisa de você: outro programa está usando o mesmo bot"), notes().getLast());
    }

    static void runbookWait() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        for (int k = 0; k < 2; k++) sysError("tool-rss", "fetch failed: java.net.ConnectException: Connection refused");
        check(notes().isEmpty() && TriagePlugin.queue.isEmpty() && TriagePlugin.find(1).status.equals("informado"), "silent: " + notes());
        sysError("tool-rss", "fetch failed: java.net.ConnectException: Connection refused");
        check(notes().equals(List.of("⚠️ #1 tool-rss: falha de rede ao falar com um serviço externo (repetiu 3 vezes hoje)")), notes().toString());
        sysError("tool-rss", "fetch failed: java.net.ConnectException: Connection refused");
        check(notes().size() == 1, "once");
    }

    static void pluginDown() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: needs_owner\nx");
        Files.writeString(TriagePlugin.logsDir.resolve("MCP.log"), "[MCP] starting notes\n[MCP] ERROR: Cannot run program \"uvx\": CreateProcess error=2\n");
        sysError("MCP", "is down: restart limit reached — see logs/MCP.log");
        check(notes().equals(List.of("⚠️ #1 Precisa de você: o programa uvx não está instalado. Instale-o, ou tire da configuração quem o usa "
                + "(por exemplo um servidor em data/mcp.json). (MCP)")), notes().toString());
        Files.writeString(TriagePlugin.logsDir.resolve("tool-x.log"), "boot\nException in thread main: boom token=abcdef123456 for 123456789\n");
        sysError("tool-x", "is down: restart limit reached — see logs/tool-x.log");
        check(notes().getLast().startsWith("🔧 #2 tool-x: is down") && TriagePlugin.queue.size() == 1, notes().toString());
        String err = TriagePlugin.find(2).error;
        check(err.contains("boom token=***") && err.contains("#id") && !err.contains("abcdef123456"), "the masked tail goes along: " + err);
    }

    static void triesSpentQuiet() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        for (int k = 0; k < 2; k++) { routineError("r", "{\"t\":\"x\"}"); TriagePlugin.solve(TriagePlugin.queue.take()); }
        routineError("r", "{\"t\":\"x\"}");
        int n = notes().size();
        routineError("r", "{\"t\":\"x\"}");
        routineError("r", "{\"t\":\"x\"}");
        check(notes().size() == n && TriagePlugin.find(1).count == 5, "only counted: " + notes());
    }

    static void masking() {
        String m = TriagePlugin.mask("GET https://api.telegram.org/bot123456789:AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw/send chat 1234567890 "
                + "api_key=sk-or-v1-abcdefabcdef1234 \"apiKey\": \"zzzsecretzzz\" Bearer eyJhbGciOiJIUzI1 mail dono@example.com exit 409");
        check(!m.contains("AAHdq") && !m.contains("1234567890") && !m.contains("abcdefabcdef") && !m.contains("zzzsecretzzz")
                && !m.contains("eyJhbG") && !m.contains("dono@") && m.contains("409") && m.contains("#id"), m);
    }

    static void logsTail() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        StringBuilder b = new StringBuilder();
        for (int k = 1; k <= 300; k++) b.append("line ").append(k).append(k == 300 ? " password=hunter2hunter" : "").append('\n');
        Files.writeString(TriagePlugin.logsDir.resolve("tool-y.log"), b);
        JsonNode r = KernelEventJson(TriagePlugin.logsTail(json("{\"source\":\"tool-y\",\"lines\":500}")));
        check(r.path("lines").size() == 200 && r.path("lines").get(199).asText().equals("line 300 password=***"), "≤ 200, masked: " + r.path("lines").get(199));
        check(KernelEventJson(TriagePlugin.logsTail(json("{\"source\":\"tool-y\"}"))).path("lines").size() == 50, "default 50");
        check(KernelEventJson(TriagePlugin.logsTail(json("{\"source\":\"TOOL-Y\",\"lines\":1}"))).path("lines").size() == 1, "any case: Boot names files by launch name");
        Files.writeString(TriagePlugin.logsDir.resolve("system.log"), "[x] [INFO] [budget] a\n[x] [ERROR] [Vault] b\n[x] [INFO] [budget] c\n");
        r = KernelEventJson(TriagePlugin.logsTail(json("{\"source\":\"vault\"}")));
        check(r.path("lines").size() == 1 && r.path("lines").get(0).asText().contains("] b"), "system.log lines of that source: " + r);
        for (String bad : new String[] {"../.env", "", "a/b"}) {
            try { TriagePlugin.logsTail(json("{\"source\":\"" + bad + "\"}")); check(false, "must refuse " + bad); }
            catch (IllegalArgumentException e) { check(e.getMessage().contains("plugin id"), e.getMessage()); }
        }
        try { TriagePlugin.logsTail(json("{\"source\":\"nobody\"}")); check(false, "no log must fail"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("no log"), e.getMessage()); }
    }

    static void catchUp() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        Files.writeString(TriagePlugin.logsDir.resolve("system.log"), String.join("\n",
                "[2026-12-03 08:50:00.000] [ERROR] [MCP] too old",
                "[2026-12-03 08:59:01.192] [ERROR] [MCP] [MCP] notas failed to start: Cannot run program \"uvx\": CreateProcess error=2",
                "[2026-12-03 08:59:02.000] [INFO] [MCP] not an error",
                "[2026-12-03 09:00:05.000] [ERROR] [MCP] after it connected: arrives live")) ;
        TriagePlugin.catchUp(T0.minusMinutes(2), T0);
        check(TriagePlugin.state.incidents.size() == 1 && notes().getFirst().startsWith("⚠️ #1 Precisa de você: o programa uvx"), notes().toString());
        TriagePlugin.catchUp(T0.minusMinutes(2), T0);                       // the triage restarted
        check(TriagePlugin.find(1).count == 1 && notes().size() == 1, "already counted: skipped");
    }

    static void restartPlugin() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        TriagePlugin.restarted.clear();
        sysError("tool-z", "is down: restart limit reached");
        JsonNode r = KernelEventJson(TriagePlugin.restart(json("{\"plugin\":\"tool-z\"}")));
        check(calls.getLast().equals("system.plugin.restart") && r.path("result").asText().equals("Restarted: tool-z"), "restarted: " + r);
        check(TriagePlugin.find(1).steps.getLast().contains("reiniciado"), "a step on its incident");
        try { TriagePlugin.restart(json("{\"plugin\":\"tool-z\"}")); check(false, "twice in 10 min must fail"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("wait"), e.getMessage()); }
        TriagePlugin.clock = () -> T0.plusMinutes(11);
        check(KernelEventJson(TriagePlugin.restart(json("{\"plugin\":\"tool-z\"}"))).path("plugin").asText().equals("tool-z"), "later: again");
        try { TriagePlugin.restart(json("{\"plugin\":\"../x\"}")); check(false, "bad id"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("plugin id"), e.getMessage()); }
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
        check(open.path("incidents").size() == 2 && open.path("incidents").get(0).path("status").asText().equals("na fila"), "open: " + open);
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
        TriagePlugin.logsDir = Files.createDirectories(TriagePlugin.stateFile.resolveSibling("logs"));
        TriagePlugin.rules = TriagePlugin.runbook(KernelEvent.MAPPER.readTree(RUNBOOK.toFile()));
        TriagePlugin.load();
        bus = new ByteArrayOutputStream();
        TriagePlugin.bus = bus;
        TriagePlugin.invoker = (cap, in, t) -> {
            calls.add(cap);
            if (cap.equals("budget.authorize")) return new KernelClient.Reply("capability.result", "{\"result\":" + authResult + "}");
            if (cap.equals("system.plugin.restart")) return new KernelClient.Reply("capability.result", "{\"result\":\"Restarted: tool-z\"}");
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
