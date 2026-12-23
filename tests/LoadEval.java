///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES RoutingEval.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * LoadEval — LIVE measurement for the concurrency plan (projects/t-kiwi/docs/concorrencia.md, C0).
 * Not part of the fast suite: it uses the real LLM (.env) and takes a few minutes.
 *
 *   jbang tests/LoadEval.java                    order pairs + load with 1, 5 and 10 sessions
 *   jbang tests/LoadEval.java --pairs 4 --n 1,5  fewer pairs / other loads
 *
 * It boots its OWN Kiwi exactly like RoutingEval (private socket, every state var in a temp
 * folder, Telegram idle, a heartbeat that never ticks, the installer stopped) — the owner's Kiwi
 * and files are untouched. Run it with the owner's Kiwi stopped or running: they share nothing.
 *
 *   1. Memory: the working set of the whole instance (Boot, kernel, every plugin process).
 *   2. Order (L2): in a new session, two prompts sent back to back ("ALFA", then "BRAVO"); the
 *      answers must arrive in that order. Counts inversions.
 *   3. Load (L4): N sessions send one short prompt at the same moment; latency of each answer
 *      (p50, max), answers missing after the wait, and rate-limit (429) lines in the logs.
 */
public class LoadEval {

    record Answer(String session, long atMs, String text) {}

    static final Map<String, List<Answer>> answers = new ConcurrentHashMap<>();

    public static void main(String[] args) throws Exception {
        int pairs = 6, waitSec = 180;
        List<Integer> loads = List.of(1, 5, 10);
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--pairs")) pairs = Integer.parseInt(args[++i]);
            if (args[i].equals("--wait"))  waitSec = Integer.parseInt(args[++i]);
            if (args[i].equals("--n"))     loads = Arrays.stream(args[++i].split(",")).map(String::trim).map(Integer::parseInt).toList();
        }
        Path tmp = Files.createTempDirectory("kiwi-load-");
        Path sock = tmp.resolve("kernel.sock");
        System.setProperty("mk8.socket", sock.toString());     // before anything reads KernelEvent

        Process kiwi = RoutingEval.boot(tmp, sock);
        StringBuilder report = new StringBuilder();
        try {
            if (!KernelSocket.awaitAlive(sock, 300_000)) throw new IllegalStateException("kernel never came up");
            if (Dev.providerOf("chat.respond", 600) == null) throw new IllegalStateException("assistant never came up");
            try (DevClient c = DevClient.connect("load-eval", List.of("chat.response"), true)) {
                c.send(KernelEvent.of("system.plugin.stop",
                        KernelEvent.MAPPER.writeValueAsString(Map.of("pluginId", "plugin-installer")), "load-eval"));
                Thread collector = Thread.ofVirtual().start(() -> collect(c));

                ask(c, "warmup", "Responda apenas: ok");             // the first turn starts the agents
                awaitAnswers(List.of("warmup"), 1, waitSec);

                line(report, "Memória da instância: " + memory(kiwi));

                int inverted = 0, incomplete = 0;
                for (int p = 1; p <= pairs; p++) {
                    String s = "order-" + p + "-" + UUID.randomUUID().toString().substring(0, 6);
                    ask(c, s, "Responda apenas com a palavra ALFA");
                    ask(c, s, "Responda apenas com a palavra BRAVO");
                    List<Answer> got = awaitAnswers(List.of(s), 2, waitSec).get(s);
                    if (got == null || got.size() < 2) { incomplete++; continue; }
                    String first = got.get(0).text().toUpperCase(), second = got.get(1).text().toUpperCase();
                    if (first.contains("BRAVO") && !first.contains("ALFA") && second.contains("ALFA")) inverted++;
                }
                line(report, "Ordem (L2): " + pairs + " pares, " + inverted + " invertido(s), " + incomplete + " incompleto(s)");

                for (int n : loads) {
                    List<String> sessions = new ArrayList<>();
                    for (int i = 0; i < n; i++) sessions.add("load" + n + "-" + i + "-" + UUID.randomUUID().toString().substring(0, 6));
                    long t0 = System.currentTimeMillis();
                    for (String s : sessions) ask(c, s, "Responda apenas: ok");
                    Map<String, List<Answer>> got = awaitAnswers(sessions, 1, waitSec);
                    List<Long> lat = new ArrayList<>();
                    for (String s : sessions) {
                        List<Answer> a = got.get(s);
                        if (a != null && !a.isEmpty()) lat.add(a.get(0).atMs() - t0);
                    }
                    Collections.sort(lat);
                    String stats = lat.isEmpty() ? "nenhuma resposta"
                            : "p50 " + secs(lat.get(lat.size() / 2)) + ", máx " + secs(lat.get(lat.size() - 1));
                    line(report, "Carga N=" + n + ": " + lat.size() + "/" + n + " respostas; " + stats);
                }
                collector.interrupt();
            }
            line(report, "Linhas com 429 nos logs da instância: " + count429(tmp.resolve("logs")));
        } finally {
            ProcessTree.stop(kiwi, 10_000);
        }
        System.out.println();
        System.out.print(report);
        System.out.println("(instância em " + tmp + ")");
    }

    static void ask(DevClient c, String session, String text) throws Exception {
        c.send(KernelEvent.withSession("chat.prompt",
                KernelEvent.MAPPER.writeValueAsString(Map.of("message", text)), "load-eval", session));
    }

    /** Reads every chat.response into {@link #answers}, by session, in arrival order. */
    static void collect(DevClient c) {
        try {
            KernelEvent ev;
            while ((ev = c.receive()) != null) {
                if (!"chat.response".equals(ev.type()) || ev.sessionId() == null) continue;
                String text = ev.payload();
                try {
                    JsonNode p = KernelEvent.MAPPER.readTree(ev.payload());
                    if (p.hasNonNull("response")) text = p.path("response").asText();
                } catch (Exception ignored) {}
                answers.computeIfAbsent(ev.sessionId(), k -> new CopyOnWriteArrayList<>())
                        .add(new Answer(ev.sessionId(), System.currentTimeMillis(), text));
            }
        } catch (Exception ignored) {}                           // closed at the end
    }

    /** Waits until each session has {@code each} answers or the time is up; what arrived. */
    static Map<String, List<Answer>> awaitAnswers(List<String> sessions, int each, int waitSec) throws Exception {
        long deadline = System.currentTimeMillis() + waitSec * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (sessions.stream().allMatch(s -> answers.getOrDefault(s, List.of()).size() >= each)) break;
            Thread.sleep(200);
        }
        Map<String, List<Answer>> out = new HashMap<>();
        for (String s : sessions) out.put(s, List.copyOf(answers.getOrDefault(s, List.of())));
        return out;
    }

    /** Working set of the boot process and all its descendants (Windows: PowerShell; else ps). */
    static String memory(Process root) throws Exception {
        List<Long> pids = new ArrayList<>(List.of(root.pid()));
        root.descendants().forEach(h -> pids.add(h.pid()));
        long javas = root.descendants().filter(h -> h.info().command().map(c -> c.toLowerCase().contains("java")).orElse(false)).count();
        String ids = String.join(",", pids.stream().map(String::valueOf).toList());
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        Process p = win
                ? new ProcessBuilder("powershell", "-NoProfile", "-Command",
                        "(Get-Process -Id " + ids + " -ErrorAction SilentlyContinue | Measure-Object WorkingSet64 -Sum).Sum").start()
                : new ProcessBuilder("sh", "-c", "ps -o rss= -p " + ids + " | awk '{s+=$1} END {print s*1024}'").start();
        String out = new String(p.getInputStream().readAllBytes()).trim();
        p.waitFor();
        long bytes = out.isEmpty() ? 0 : Long.parseLong(out.split("\\s+")[0]);
        return String.format("%.0f MB em %d processos (%d JVMs)", bytes / 1048576.0, pids.size(), javas);
    }

    static long count429(Path logs) throws Exception {
        if (!Files.isDirectory(logs)) return 0;
        long n = 0;
        try (var files = Files.list(logs)) {
            for (Path f : files.filter(f -> f.toString().endsWith(".log")).toList())
                n += Files.readAllLines(f, java.nio.charset.StandardCharsets.ISO_8859_1).stream()
                        .filter(l -> l.contains(" 429") || l.contains("429 ") || l.contains("Too Many Requests")).count();
        }
        return n;
    }

    static String secs(long ms) { return String.format("%.1f s", ms / 1000.0); }

    static void line(StringBuilder sb, String s) { System.out.println("[LOAD] " + s); sb.append(s).append(System.lineSeparator()); }
}
