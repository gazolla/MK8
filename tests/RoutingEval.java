///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../launcher/Dev.java
//SOURCES ../launcher/TeamReport.java
//SOURCES ../kernel/Jbang.java
//SOURCES RecipeApp.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * RoutingEval — LIVE check of where the assistant sends each message (the routes R0–R6 of
 * agents/assistant/persona.md). Not part of the fast suite: it uses the real LLM and search keys
 * (.env) and takes several minutes.
 *
 *   jbang tests/RoutingEval.java                 all cases of tests/fixtures/routing-cases.json
 *   jbang tests/RoutingEval.java --only 5        the first 5 cases
 *   jbang tests/RoutingEval.java --from 25       from case 25 on (the collaboration cases)
 *   jbang tests/RoutingEval.java --wait 120      seconds to wait for each answer (default 180)
 *
 * It boots its OWN Kiwi on a private socket, with mind/, workspace, scratch, workflows, budget,
 * agent sessions and MCP config in a temporary folder, Telegram idle and a heartbeat that never ticks — the owner's
 * Kiwi and files are untouched. The plugin installer is stopped first, so a creation request
 * can never install anything. Each message goes in a new session; the route is read from the
 * capabilities the assistant invokes for it until it answers: the highest route among them
 * (R5 > R4 > R3 > R2 > R1), so a quick lookup made on the way (the date) does not hide where the
 * work went. A case whose flow runs into a budget limit (`max … reached` in a result or in the
 * answer) fails even on the right route: the flow must fit the agents' budgets. Bookkeeping calls — context, approvals, the catalog — are skipped; no call is R0. The route is read from what the catalog says of
 * that capability (its plugin type and tags), never from its name, so a specialist added or
 * renamed later is classified the same way. Exit 0 when at least 90% of the cases match.
 */
public class RoutingEval {

    static final Path ROOT  = Path.of("").toAbsolutePath().getFileName().toString().equals("tests")
            ? Path.of("..").toAbsolutePath().normalize() : Path.of("").toAbsolutePath();
    static final Path CASES = ROOT.resolve("tests/fixtures/routing-cases.json");

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("kiwi-routing-");
        Path sock = tmp.resolve("kernel.sock");
        System.setProperty("mk8.socket", sock.toString());     // before anything reads KernelEvent
        APP = RecipeApp.of(ROOT, args, true);                   // projects/t-kiwi, or --recipe <name>
        args = RecipeApp.rest(args);
        Set<Path> before = plugins();                           // the cases create plugins: removed at the end

        int only = Integer.MAX_VALUE, waitSec = 180, from = 1;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--only")) only = Integer.parseInt(args[++i]);
            if (args[i].equals("--wait")) waitSec = Integer.parseInt(args[++i]);
            if (args[i].equals("--from")) from = Integer.parseInt(args[++i]);
        }
        JsonNode cases = KernelEvent.MAPPER.readTree(CASES.toFile()).path("cases");

        Process kiwi = boot(tmp, sock);
        int pass = 0, total = 0;
        List<String> misses = new ArrayList<>();
        try {
            if (!KernelSocket.awaitAlive(sock, 300_000)) throw new IllegalStateException("kernel never came up");
            if (Dev.providerOf("chat.respond", 600) == null) throw new IllegalStateException("assistant never came up");
            loadCatalog();
            try (DevClient c = DevClient.connect("routing-eval", List.of("chat.response"), true)) {
                c.send(KernelEvent.of("system.plugin.stop",
                        KernelEvent.MAPPER.writeValueAsString(Map.of("pluginId", "plugin-installer")), "routing-eval"));
                int index = 0;
                for (JsonNode tc : cases) {
                    if (++index < from) continue;
                    if (total >= only) break;
                    total++;
                    String msg = tc.path("message").asText();
                    Set<String> want = new HashSet<>();
                    tc.path("routes").forEach(r -> want.add(r.asText()));
                    long t0 = System.currentTimeMillis();
                    lastAnswer = "(none)";
                    String session = "eval-" + total + "-" + UUID.randomUUID().toString().substring(0, 6);
                    String got = route(c, msg, session, waitSec);
                    boolean limitHit = limitHit(tmp.resolve("logs"), session);
                    long sec = (System.currentTimeMillis() - t0) / 1000;
                    int maxSec = tc.path("maxSeconds").asInt(0);           // collaboration cases: the chat stays free
                    boolean ok = want.contains(got.split(" ")[0]) && (maxSec == 0 || sec <= maxSec) && !limitHit;
                    if (maxSec > 0 && sec > maxSec) got += " (answered after " + sec + "s, limit " + maxSec + "s)";
                    if (limitHit) got += " (the flow ran into a budget limit)";
                    if (ok) pass++; else misses.add(msg + " → " + got + " (expected " + want + ")" + System.lineSeparator() + "      answer: " + lastAnswer);
                    System.out.printf("%s %-4s %s%n", ok ? "✓" : "✗", got.split(" ")[0], msg);
                }
            }
        } finally {
            ProcessTree.stop(kiwi, 10_000);
            for (Path p : plugins()) if (!before.contains(p)) deleteTree(p);
            APP.remove();
        }
        System.out.println();
        misses.forEach(m -> System.out.println("  ✗ " + m));
        double rate = total == 0 ? 0 : pass * 100.0 / total;
        System.out.printf("Routing: %d/%d (%.0f%%)%n", pass, total, rate);
        System.out.println();                                  // each agent's feedback for this run
        System.out.print(TeamReport.report(TeamReport.read(tmp.resolve("logs"), "")));
        System.exit(rate >= 90 ? 0 : 1);
    }

    /** Sends one message in a new session; the route of the assistant's first real call, or R0. */
    static String route(DevClient c, String message, String session, int waitSec) throws Exception {
        c.send(KernelEvent.withSession("chat.prompt",
                KernelEvent.MAPPER.writeValueAsString(Map.of("message", message)), "routing-eval", session));
        long deadline = System.currentTimeMillis() + waitSec * 1000L;
        Thread alarm = Thread.ofVirtual().start(() -> {       // receive() blocks: at the deadline one
            try {                                              // reply of our own wakes the loop up,
                Thread.sleep(waitSec * 1000L + 500);           // so a silent Kiwi is a "timeout", not a hang
                c.send(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"system.capability.list\"}",
                        "routing-eval", UUID.randomUUID().toString(), null));
            } catch (Exception ignored) {}
        });
        try { return awaitRoute(c, session, deadline); } finally { alarm.interrupt(); }
    }

    static String lastAnswer = "";                           // shown with a miss: what the owner saw

    /** Whether any agent of this run logged a budget limit for the session (MissionRunner.limitLine). */
    static boolean limitHit(Path logs, String session) throws Exception {
        if (!Files.isDirectory(logs)) return false;
        try (var files = Files.list(logs)) {
            for (Path f : files.filter(x -> x.toString().endsWith(".log")).toList())
                for (String line : Files.readAllLines(f, java.nio.charset.StandardCharsets.ISO_8859_1))
                    if (line.contains("BUDGET-LIMIT ") && line.contains("session=" + session)) return true;
        }
        return false;
    }

    static String awaitRoute(DevClient c, String session, long deadline) throws Exception {
        String route = null;
        KernelEvent ev;
        while (System.currentTimeMillis() < deadline && (ev = c.receive()) != null) {
            if (!session.equals(ev.sessionId())) continue;
            if ("capability.invoke".equals(ev.type()) && "assistant".equals(ev.source())) {
                String r = routeOf(KernelEvent.MAPPER.readTree(ev.payload()));
                if (r != null && (route == null || rank(r) > rank(route))) route = r;
            }
            if ("chat.response".equals(ev.type())) {
                lastAnswer = ev.payload().length() > 300 ? ev.payload().substring(0, 300) + "…" : ev.payload();
                return route == null ? "R0" : route;
            }
        }
        return route == null ? "timeout" : "timeout(" + route + ")";   // no answer = the owner was left waiting
    }

    /**
     * The route of one invoke. A one-task workflow is the work of its task (a plugin creation the
     * runtime runs in the background is R4, a problem handed to the problem solver is R6); a
     * workflow of several tasks is R3.
     */
    static String routeOf(JsonNode invoke) {
        String cap = invoke.path("name").asText();
        JsonNode dag = invoke.path("input").path("dag");
        if (dag.isTextual()) {                                 // the engine also takes the DAG as JSON text
            try { dag = KernelEvent.MAPPER.readTree(dag.asText()); } catch (Exception e) { dag = KernelEvent.MAPPER.createObjectNode(); }
        }
        JsonNode tasks = dag.path("tasks");
        if (cap.equals("system.workflow.submit") && tasks.size() == 1) {
            String r = routeOf(tasks.get(0).path("capability").asText());
            if (r != null) return r;
        }
        return routeOf(cap);
    }

    /** R1 < R2 < … < R6; anything else (an unknown capability) ranks lowest. */
    static int rank(String route) {
        char c = route.charAt(0) == 'R' && route.length() > 1 ? route.charAt(1) : '0';
        return Character.isDigit(c) ? c - '0' : 0;
    }

    /** capability → {plugin type, tags}, from the live kernel catalog (system.capability.list). */
    static final Map<String, Set<String>> TAGS  = new HashMap<>();
    static final Map<String, String>      TYPES = new HashMap<>();

    static void loadCatalog() throws Exception {
        String corrId = UUID.randomUUID().toString();
        try (DevClient c = DevClient.connect("routing-eval-catalog", List.of("capability.result"))) {
            KernelEvent ev = c.request(KernelEvent.withCorrelation("capability.invoke",
                    KernelEvent.MAPPER.writeValueAsString(Map.of("name", "system.capability.list")),
                    "routing-eval-catalog", corrId, null), 10_000L, e -> corrId.equals(e.correlationId()));
            JsonNode r = KernelEvent.MAPPER.readTree(ev.payload());
            JsonNode list = r.has("result") ? KernelEvent.MAPPER.readTree(r.get("result").asText()) : r;
            for (JsonNode e : list) {
                Set<String> tags = new HashSet<>();
                e.path("tags").forEach(t -> tags.add(t.asText()));
                TAGS.put(e.path("capability").asText(), tags);
                TYPES.put(e.path("capability").asText(), e.path("type").asText(""));
            }
        }
    }

    /** The route a capability stands for, from its tags and type; null for bookkeeping (keep waiting). */
    static String routeOf(String cap) {
        Set<String> t = TAGS.getOrDefault(cap, Set.of());
        if (t.contains("troubleshooting"))                                         return "R6 " + cap;
        if (t.contains("goal") || t.contains("context-owner"))                       return "R5 " + cap;
        if (t.contains("context") || t.contains("budget") || t.contains("approval")
                || t.contains("approval-owner") || cap.startsWith("system.capability")
                || cap.equals("system.workflow.routine.list"))                         return null;   // a lookup, not work
        if (t.contains("research") || t.contains("writing") || t.contains("document")) return "R2 " + cap;
        if (t.contains("planning") || t.contains("workflow"))                        return "R3 " + cap;
        if (t.contains("plugin") || t.contains("code") || t.contains("install"))     return "R4 " + cap;
        if ("tool".equals(TYPES.get(cap)) || t.contains("mcp"))                      return "R1 " + cap;
        return "other " + cap;
    }

    /** The application under test: projects/t-kiwi, or one built from --recipe. */
    static RecipeApp.App APP;

    /** Plugin folders of the application (tools/, agents/): the eval leaves the repository as it found it. */
    static Set<Path> plugins() throws Exception {
        Set<Path> out = new HashSet<>();
        for (String dir : List.of("tools", "agents"))
            try (var s = Files.list(APP.dir().resolve(dir))) { s.filter(Files::isDirectory).forEach(out::add); }
        return out;
    }

    static void deleteTree(Path p) throws Exception {
        try (var s = Files.walk(p)) { for (Path f : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(f); }
        System.out.println("[EVAL] removed plugin created by the run: " + p);
    }

    /** launcher/Boot.java --dev --app=<the app> on the private socket, everything stateful in tmp. */
    static Process boot(Path tmp, Path sock) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd("jbang", "launcher/Boot.java", "--dev", "--app=" + APP.name(), "--no-onboard"))
                .directory(ROOT.toFile())
                .redirectErrorStream(true)
                .redirectOutput(tmp.resolve("boot.log").toFile());
        Map<String, String> env = pb.environment();
        env.put("MK8_SOCKET", sock.toString());
        env.put("MK8_MIND_DIR", tmp.resolve("mind").toString());
        env.put("MK8_WORKSPACE_DIR", tmp.resolve("workspace").toString());
        env.put("MK8_SCRATCH_DIR", tmp.resolve("scratch").toString());
        env.put("MK8_WORKFLOW_DB", tmp.resolve("workflows.db").toString());
        env.put("MK8_LOGS_DIR", tmp.resolve("logs").toString());            // its [TEAM] lines stay apart from the owner's
        env.put("MK8_SESSIONS_DIR", tmp.resolve("sessions").toString());
        env.put("MK8_BUDGET_FILE", tmp.resolve("budget.json").toString());
        env.put("MK8_MCP_CONFIG", tmp.resolve("mcp.json").toString());
        env.put("MK8_VAULT_DIR", tmp.resolve("vault").toString());
        env.put("MK8_TRIAGE_FILE", tmp.resolve("triage.json").toString());   // Boot refuses a partial set (INSTANCE_VARS)
        env.put("MK8_DASHBOARD_PORT", "18089");
        env.put("MK8_HEARTBEAT_SECONDS", "864000");
        env.put("TELEGRAM_BOT_TOKEN", " ");                       // blank: the Telegram plugin stays idle
        Files.createDirectories(tmp.resolve("workspace"));
        System.out.println("[EVAL] Booting an isolated " + APP.name() + " (log: " + tmp.resolve("boot.log") + ")");
        return pb.start();
    }
}
