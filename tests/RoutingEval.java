///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/dev/Dev.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * RoutingEval — LIVE check of where the assistant sends each message (the routes R0–R5 of
 * agents/assistant/persona.md). Not part of the fast suite: it uses the real LLM and search keys
 * (.env) and takes several minutes.
 *
 *   jbang tests/RoutingEval.java                 all cases of tests/fixtures/routing-cases.json
 *   jbang tests/RoutingEval.java --only 5        the first 5 cases
 *   jbang tests/RoutingEval.java --wait 120      seconds to wait for each answer (default 180)
 *
 * It boots its OWN Kiwi on a private socket, with mind/, workspace, scratch, workflows, budget and
 * MCP config in a temporary folder, Telegram idle and a heartbeat that never ticks — the owner's
 * Kiwi and files are untouched. The plugin installer is stopped first, so a creation request
 * can never install anything. Each message goes in a new session; the route is read from the
 * first capability the assistant invokes for it (bookkeeping calls — context, approvals, the
 * catalog — are skipped; no call at all is R0). Exit 0 when at least 90% of the cases match.
 */
public class RoutingEval {

    static final Path ROOT  = Path.of("").toAbsolutePath().getFileName().toString().equals("tests")
            ? Path.of("..").toAbsolutePath().normalize() : Path.of("").toAbsolutePath();
    static final Path CASES = ROOT.resolve("tests/fixtures/routing-cases.json");

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("kiwi-routing-");
        Path sock = tmp.resolve("kernel.sock");
        System.setProperty("mk8.socket", sock.toString());     // before anything reads KernelEvent

        int only = Integer.MAX_VALUE, waitSec = 180;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--only")) only = Integer.parseInt(args[++i]);
            if (args[i].equals("--wait")) waitSec = Integer.parseInt(args[++i]);
        }
        JsonNode cases = KernelEvent.MAPPER.readTree(CASES.toFile()).path("cases");

        Process kiwi = boot(tmp, sock);
        int pass = 0, total = 0;
        List<String> misses = new ArrayList<>();
        try {
            if (!KernelSocket.awaitAlive(sock, 300_000)) throw new IllegalStateException("kernel never came up");
            if (Dev.providerOf("chat.respond", 600) == null) throw new IllegalStateException("assistant never came up");
            try (DevClient c = DevClient.connect("routing-eval", List.of("chat.response"), true)) {
                c.send(KernelEvent.of("system.plugin.stop",
                        KernelEvent.MAPPER.writeValueAsString(Map.of("pluginId", "plugin-installer")), "routing-eval"));
                for (JsonNode tc : cases) {
                    if (total >= only) break;
                    total++;
                    String msg = tc.path("message").asText();
                    Set<String> want = new HashSet<>();
                    tc.path("routes").forEach(r -> want.add(r.asText()));
                    String got = route(c, msg, "eval-" + total + "-" + UUID.randomUUID().toString().substring(0, 6), waitSec);
                    boolean ok = want.contains(got.split(" ")[0]);
                    if (ok) pass++; else misses.add(msg + " → " + got + " (expected " + want + ")");
                    System.out.printf("%s %-4s %s%n", ok ? "✓" : "✗", got.split(" ")[0], msg);
                }
            }
        } finally {
            ProcessTree.stop(kiwi, 10_000);
        }
        System.out.println();
        misses.forEach(m -> System.out.println("  ✗ " + m));
        double rate = total == 0 ? 0 : pass * 100.0 / total;
        System.out.printf("Routing: %d/%d (%.0f%%)%n", pass, total, rate);
        System.exit(rate >= 90 ? 0 : 1);
    }

    /** Sends one message in a new session; the route of the assistant's first real call, or R0. */
    static String route(DevClient c, String message, String session, int waitSec) throws Exception {
        c.send(KernelEvent.withSession("chat.prompt",
                KernelEvent.MAPPER.writeValueAsString(Map.of("message", message)), "routing-eval", session));
        String route = null;
        long deadline = System.currentTimeMillis() + waitSec * 1000L;
        KernelEvent ev;
        while (System.currentTimeMillis() < deadline && (ev = c.receive()) != null) {
            if (!session.equals(ev.sessionId())) continue;
            if (route == null && "capability.invoke".equals(ev.type()) && "assistant".equals(ev.source())) {
                String cap = KernelEvent.MAPPER.readTree(ev.payload()).path("name").asText();
                route = routeOf(cap);
            }
            if ("chat.response".equals(ev.type())) return route == null ? "R0" : route;
        }
        return route == null ? "timeout" : route;
    }

    /** The route a capability stands for; null for bookkeeping calls (keep waiting). */
    static String routeOf(String cap) {
        if (cap.startsWith("context.goal.") || cap.equals("agent.steward"))          return "R5 " + cap;
        if (cap.startsWith("context.") || cap.startsWith("budget.") || cap.startsWith("system.capability")) return null;
        if (cap.equals("agent.research") || cap.equals("agent.write"))              return "R2 " + cap;
        if (cap.equals("agent.plan") || cap.equals("system.workflow.submit"))       return "R3 " + cap;
        if (cap.equals("agent.create") || cap.startsWith("agent.code.") || cap.startsWith("tool.plugin.")) return "R4 " + cap;
        if (cap.startsWith("tool.") || cap.startsWith("mcp."))                      return "R1 " + cap;
        return "other " + cap;
    }

    /** Boot.java --dev on the private socket, everything stateful in tmp. */
    static Process boot(Path tmp, Path sock) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd("jbang", "projects/Kiwi/Boot.java", "--dev"))
                .directory(ROOT.toFile())
                .redirectErrorStream(true)
                .redirectOutput(tmp.resolve("boot.log").toFile());
        Map<String, String> env = pb.environment();
        env.put("MK8_SOCKET", sock.toString());
        env.put("MK8_MIND_DIR", tmp.resolve("mind").toString());
        env.put("MK8_WORKSPACE_DIR", tmp.resolve("workspace").toString());
        env.put("MK8_SCRATCH_DIR", tmp.resolve("scratch").toString());
        env.put("MK8_WORKFLOW_DB", tmp.resolve("workflows.db").toString());
        env.put("MK8_BUDGET_FILE", tmp.resolve("budget.json").toString());
        env.put("MK8_MCP_CONFIG", tmp.resolve("mcp.json").toString());
        env.put("MK8_DASHBOARD_PORT", "18089");
        env.put("MK8_HEARTBEAT_SECONDS", "864000");
        env.put("TELEGRAM_BOT_TOKEN", " ");                       // blank: the Telegram plugin stays idle
        Files.createDirectories(tmp.resolve("workspace"));
        System.out.println("[EVAL] Booting an isolated Kiwi (log: " + tmp.resolve("boot.log") + ")");
        return pb.start();
    }
}
