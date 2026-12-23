///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/system/triage/TriagePlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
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
    static final Map<String, Object> canned = new java.util.HashMap<>();   // capability → its result (health)
    static ByteArrayOutputStream bus;
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 3, 9, 0);
    static final java.nio.file.Path RUNBOOK = Files.exists(java.nio.file.Path.of("projects/t-kiwi/system/triage/runbook.json"))
            ? java.nio.file.Path.of("projects/t-kiwi/system/triage/runbook.json") : Workspace.PROJECT_ROOT.resolve("system/triage/runbook.json");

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
        test("start-up check: a missing key told at once; gone at the next start → ✅", TriageTests::bootCheck);
        test("system.health: plugins, workflows, approvals, budget, security, incidents", TriageTests::health);
        test("sweep: plugin down, stuck workflow, approval expiring — each once", TriageTests::sweep);
        test("sweep: budget used up (detalhado only), repeated security block", TriageTests::sweepGovernance);
        test("learn: avisar answers at once, ignorar is quiet, esquecer undoes", TriageTests::learn);
        test("resolve: closes one shown resolved, quietly; leaves one the triage is on", TriageTests::resolve);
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
        // The token is fake, and built at run time so no secret scanner mistakes it for a real one.
        String m = TriagePlugin.mask("GET https://api.telegram.org/bot123456789:" + "AAHdq".repeat(7) + "/send chat 1234567890 "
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

    static void bootCheck() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        Path log = TriagePlugin.logsDir.resolve("system.log");
        String key = "[2026-12-03 08:58:00.000] [ERROR] [boot] environment variable OPENROUTER_API_KEY is not set — assistant cannot reach the LLM\n";
        Files.writeString(log, "[2026-12-03 08:58:00.000] [INFO] [boot] Kiwi starting\n" + key);
        TriagePlugin.catchUp(T0.minusMinutes(10), T0);
        check(notes().equals(List.of("⚠️ #1 Precisa de você: falta a variável OPENROUTER_API_KEY. Defina OPENROUTER_API_KEY no .env "
                + "(ou onde o Kiwi é iniciado) e reinicie o Kiwi. (boot)")), "at once: " + notes());
        TriagePlugin.clock = () -> T0.plusMinutes(5);                          // the triage alone restarts: no new start
        TriagePlugin.catchUp(T0.minusMinutes(5), T0.plusMinutes(5));
        check(TriagePlugin.find(1).status.equals("precisa de você") && notes().size() == 1, "same start: still open");
        Files.writeString(log, "[2026-12-03 09:06:00.000] [INFO] [boot] Kiwi starting\n", java.nio.file.StandardOpenOption.APPEND);
        TriagePlugin.clock = () -> T0.plusMinutes(7);
        TriagePlugin.catchUp(T0.minusMinutes(3), T0.plusMinutes(7));
        check(TriagePlugin.find(1).status.equals("resolvido") && notes().getLast().startsWith("✅ #1 Resolvido: environment variable OPENROUTER_API_KEY"), notes().toString());
        Files.writeString(log, "[2026-12-03 09:20:00.000] [INFO] [boot] Kiwi starting\n" + key.replace("08:58", "09:20"), java.nio.file.StandardOpenOption.APPEND);
        TriagePlugin.clock = () -> T0.plusMinutes(21);
        TriagePlugin.catchUp(T0.plusMinutes(11), T0.plusMinutes(21));
        check(TriagePlugin.find(1).status.equals("precisa de você") && notes().getLast().startsWith("⚠️ #1 Precisa de você"), "back again: told again: " + notes());
    }

    /** Canned answers as the real plugins give them (the kernel and the workflow answer JSON text). */
    static void systemAnswers(String workflows, String approvals) throws Exception {
        canned.put("system.plugin.list", "[{\"pluginId\":\"assistant\",\"alive\":true},{\"pluginId\":\"tool-q\",\"alive\":false}]");
        canned.put("system.workflow.status", workflows);
        canned.put("budget.approval.list", json(approvals));
        canned.put("budget.status", json("{\"date\":\"2026-12-03\",\"subjects\":{\"steward\":{\"daily\":{\"workflow\":3,\"tasks\":10},"
                + "\"usedToday\":{\"workflow\":3,\"tasks\":4}}}}"));
    }

    static void health() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        systemAnswers("{\"workflows\":[{\"workflowId\":\"w1\",\"status\":\"RUNNING\"},{\"workflowId\":\"w2\",\"status\":\"DONE\"}]}",
                "{\"approvals\":[{\"id\":\"a1\",\"subject\":\"steward\",\"status\":\"pending\",\"summary\":\"resumo\",\"expiresAt\":\"2026-12-03T14:00:00\"}]}");
        Files.writeString(TriagePlugin.logsDir.resolve("Kernel.log"),
                "[2026-12-03 08:10:00.000] [SECURITY] Blocked tool.x from=steward: caller type 'agent' is not allowed for tool.x\n"
                + "[2026-12-02 08:10:00.000] [SECURITY] Blocked tool.x from=steward: yesterday\n");
        routineError("r", "{\"t\":\"x\"}");
        JsonNode h = KernelEventJson(TriagePlugin.health());
        check(h.path("plugins").path("up").asInt() == 1 && h.path("plugins").path("down").get(0).asText().equals("tool-q"), "plugins: " + h.path("plugins"));
        check(h.path("workflows").path("running").asInt() == 1 && h.path("workflows").path("stuck").isEmpty() && h.path("workflows").path("done").asInt() == 1, "workflows: " + h.path("workflows"));
        check(h.path("approvals").path("pending").get(0).path("id").asText().equals("a1"), "approvals: " + h.path("approvals"));
        check(h.path("budget").path("usedUp").get(0).asText().equals("steward workflow 3/3"), "budget: " + h.path("budget"));
        check(h.path("security").path("blockedToday").size() == 1 && h.path("security").path("blockedToday").get(0).path("count").asInt() == 1, "security: " + h.path("security"));
        check(h.path("incidents").path("today").asInt() == 1 && h.path("incidents").path("open").size() == 1 && h.path("level").asText().equals("normal"), "incidents: " + h.path("incidents"));
        canned.clear();
        JsonNode none = KernelEventJson(TriagePlugin.health());
        check(none.path("plugins").asText().equals("unavailable") && none.path("incidents").path("today").asInt() == 1, "a plugin that does not answer: " + none);
    }

    static void sweep() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        systemAnswers("[{\"workflowId\":\"w1\",\"status\":\"RUNNING\"}]",
                "{\"approvals\":[{\"id\":\"a1\",\"subject\":\"steward\",\"status\":\"pending\",\"summary\":\"organizar a pasta\",\"expiresAt\":\"2026-12-03T14:00:00\"},"
                + "{\"id\":\"a2\",\"subject\":\"steward\",\"status\":\"pending\",\"summary\":\"longe\",\"expiresAt\":\"2026-12-05T14:00:00\"}]}");
        TriagePlugin.sweep();
        var down = TriagePlugin.state.incidents.stream().filter(i -> i.source.equals("tool-q")).findFirst().orElseThrow();
        check(down.status.equals("na fila"), "the plugin that is not running goes to the troubleshooter: " + down.status);
        check(notes().stream().anyMatch(n -> n.startsWith("🔔 #") && n.contains("14:00") && n.contains("organizar a pasta")), "reminded: " + notes());
        check(notes().stream().noneMatch(n -> n.contains("longe")), "not yet: the far one");
        check(TriagePlugin.state.incidents.stream().noneMatch(i -> i.source.startsWith("workflow")), "w1 just started");
        int n = notes().size();
        TriagePlugin.clock = () -> T0.plusMinutes(61);
        TriagePlugin.sweep();
        var stuck = TriagePlugin.state.incidents.stream().filter(i -> i.source.equals("workflow w1")).findFirst().orElseThrow();
        check(stuck.status.equals("na fila") && notes().getLast().startsWith("🔧 #" + stuck.id + " O workflow w1"), "stuck → troubleshooter: " + notes());
        check(notes().size() == n + 1, "the approval and the plugin are not told again: " + notes());
        TriagePlugin.clock = () -> T0.plusMinutes(80);
        TriagePlugin.sweep();
        check(notes().size() == n + 1 && TriagePlugin.queue.size() == 2, "each once");
    }

    static void sweepGovernance() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        systemAnswers("[]", "{\"approvals\":[]}");
        canned.put("system.plugin.list", "[]");
        String line = "[2026-12-03 08:10:00.000] [SECURITY] Blocked tool.x from=steward: caller type 'agent' is not allowed for tool.x\n";
        Files.writeString(TriagePlugin.logsDir.resolve("Kernel.log"), line + line);
        TriagePlugin.sweep();
        var budget = TriagePlugin.state.incidents.stream().filter(i -> i.source.equals("orçamento")).findFirst().orElseThrow();
        check(budget.status.equals("informado") && notes().isEmpty(), "budget: noted, said only in detalhado: " + notes());
        check(TriagePlugin.state.incidents.stream().noneMatch(i -> i.source.equals("segurança")), "two blocks: not yet");
        Files.writeString(TriagePlugin.logsDir.resolve("Kernel.log"), line + line + line);
        TriagePlugin.sweep();
        TriagePlugin.sweep();
        check(notes().size() == 1 && notes().getFirst().startsWith("🛡️ #") && notes().getFirst().contains("3 vezes") && notes().getFirst().contains("Não contornei"), notes().toString());
        fresh("{\"allowed\":true}", "OUTCOME: resolved\nok");
        TriagePlugin.level(json("{\"level\":\"detalhado\"}"));
        systemAnswers("[]", "{\"approvals\":[]}");
        TriagePlugin.sweep();
        check(notes().stream().anyMatch(t -> t.startsWith("📊 #") && t.contains("steward") && t.contains("renova amanhã")), "detalhado: " + notes());
    }

    static void learn() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: needs_owner\nO servidor X precisa de login: rode 'x login'.");
        sysError("tool-x", "session expired for account 42");
        TriagePlugin.solve(TriagePlugin.queue.take());
        check(notes().getLast().endsWith("(Para eu responder direto da próxima vez, diga \"aprenda o #1\".)"), notes().getLast());
        JsonNode r = KernelEventJson(TriagePlugin.learn(json("{\"id\":\"#1\"}")));
        check(r.path("action").asText().equals("avisar") && r.path("learned").asInt() == 1, "learned: " + r);
        TriagePlugin.clock = () -> T0.plusDays(2);
        sysError("tool-x", "session expired for account 43");
        check(TriagePlugin.queue.isEmpty() && notes().getLast().equals("⚠️ #2 Precisa de você: O servidor X precisa de login: rode 'x login'. (tool-x)"), notes().getLast());
        TriagePlugin.learn(json("{\"id\":\"#2\",\"action\":\"ignorar\"}"));
        TriagePlugin.clock = () -> T0.plusDays(4);
        int n = notes().size();
        sysError("tool-x", "session expired for account 44");
        check(notes().size() == n && TriagePlugin.queue.isEmpty() && TriagePlugin.find(3).status.equals("informado"), "ignorar: quiet");
        TriagePlugin.learn(json("{\"id\":\"#3\",\"action\":\"esquecer\"}"));
        TriagePlugin.clock = () -> T0.plusDays(6);
        sysError("tool-x", "session expired for account 45");
        check(TriagePlugin.queue.size() == 1 && TriagePlugin.state.learned.isEmpty(), "esquecer: the troubleshooter again");
        routineError("r", "{\"t\":\"x\"}");
        int routine = TriagePlugin.state.incidents.getLast().id;
        try { TriagePlugin.learn(json("{\"id\":\"#" + routine + "\"}")); check(false, "a routine is not learned"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("fixed, not learned"), e.getMessage()); }
        try { TriagePlugin.learn(json("{\"id\":\"#1\",\"action\":\"sempre\"}")); check(false, "bad action"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("avisar"), e.getMessage()); }
    }

    static void resolve() throws Exception {
        fresh("{\"allowed\":true}", "OUTCOME: needs_owner\nReiniciei, mas não confirmei que voltou.");
        sysError("telegram", "poll failed: timeout");
        TriagePlugin.solve(TriagePlugin.queue.take());
        check(TriagePlugin.find(1).status.equals("precisa de você"), "needs the owner: " + TriagePlugin.find(1).status);
        int n = notes().size();
        JsonNode r = KernelEventJson(TriagePlugin.resolve(json("{\"id\":\"#1\",\"note\":\"o dono confirmou que o bot responde\"}"), "ASSISTANT"));
        var i = TriagePlugin.find(1);
        check(r.path("status").asText().equals("resolvido") && i.status.equals("resolvido") && i.outcome.equals("resolved"), "closed: " + r);
        check(i.steps.getLast().contains("resolvido por ASSISTANT: o dono confirmou"), "step: " + i.steps.getLast());
        check(notes().size() == n, "no note: whoever closed it tells the owner");
        JsonNode open = KernelEventJson(TriagePlugin.incidents(json("{\"open\":true}")));
        check(open.path("incidents").isEmpty(), "no longer listed as open: " + open);
        r = KernelEventJson(TriagePlugin.resolve(json("{\"id\":\"1\"}"), "ASSISTANT"));
        check(r.path("note").asText().contains("already"), "again: " + r);
        sysError("tool-y", "boom");                                       // queued: the triage is on it
        r = KernelEventJson(TriagePlugin.resolve(json("{\"id\":\"#2\"}"), "TROUBLESHOOTER"));
        check(TriagePlugin.find(2).status.equals("na fila") && r.path("note").asText().contains("closes when"), "left to the triage: " + r);
        try { TriagePlugin.resolve(json("{\"id\":\"#99\"}"), "X"); check(false, "unknown id"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("no incident #99"), e.getMessage()); }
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
        TriagePlugin.restarted.clear();
        sysError("TOOL-Y", "is down: restart limit reached");                         // a log names it in upper case
        check(KernelEventJson(TriagePlugin.restart(json("{\"plugin\":\"TOOL-Y\"}"))).path("plugin").asText().equals("tool-y")
                && calls.getLast().equals("system.plugin.restart"), "the id from an upper-case log source");
        check(TriagePlugin.openBySource("tool-y").steps.getLast().contains("reiniciado"), "a step on its upper-case incident");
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
        JsonNode mcp = KernelEventJson(TriagePlugin.incidents(json("{\"source\":\"mcp\"}")));
        check(mcp.path("incidents").size() == 1 && mcp.path("incidents").get(0).path("source").asText().equals("MCP")
                && mcp.path("incidents").get(0).path("opened").asText().equals(T0.toString()), "one plugin's, by its id: " + mcp);
        TriagePlugin.clock = () -> T0.plusMinutes(30);
        sysError("tool-datetime", "down");
        TriagePlugin.clock = () -> T0;
        JsonNode after = KernelEventJson(TriagePlugin.incidents(json("{\"since\":\"" + T0.plusMinutes(10) + "\"}")));
        check(after.path("incidents").size() == 1 && after.path("incidents").get(0).path("source").asText().equals("tool-datetime"), "after a time: " + after);
        check(KernelEventJson(TriagePlugin.incidents(json("{\"source\":\"TOOL_DATETIME\",\"since\":\"" + T0.plusMinutes(10) + "\"}")))
                .path("incidents").size() == 1, "any spelling of the name");
        check(KernelEventJson(TriagePlugin.incidents(json("{\"source\":\"tool-rss\"}"))).path("incidents").isEmpty(), "another plugin's: none");
        check(mcp.path("incidents").get(0).path("rule").asText().isEmpty(), "no rule answered it: " + mcp);
        sysError("tool-z", "stopped unexpectedly (exit code 1) — see logs/tool-z.log");
        JsonNode z = KernelEventJson(TriagePlugin.incidents(json("{\"source\":\"tool-z\"}"))).path("incidents").get(0);
        check(z.path("rule").asText().equals("plugin-crashed") && z.path("status").asText().equals("informado"), "the rule that answered it: " + z);
        TriagePlugin.clock = () -> T0.plusMinutes(40);
        sysError("tool-z", "stopped unexpectedly (exit code 1) — see logs/tool-z.log");
        TriagePlugin.clock = () -> T0;
        JsonNode again = KernelEventJson(TriagePlugin.incidents(json("{\"source\":\"tool-z\"}"))).path("incidents").get(0);
        check(again.path("count").asInt() == 2 && again.path("seen").asText().equals(T0.plusMinutes(40).toString())
                && again.path("opened").asText().equals(T0.toString()), "seen: when it last happened: " + again);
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
        canned.clear();
        TriagePlugin.running.clear();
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
            if (canned.containsKey(cap)) return new KernelClient.Reply("capability.result",
                    KernelEvent.MAPPER.writeValueAsString(Map.of("result", canned.get(cap))));
            if (!cap.equals("agent.troubleshoot")) return null;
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
