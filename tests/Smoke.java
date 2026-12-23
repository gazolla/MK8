///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../kernel/Jbang.java
//SOURCES RecipeApp.java

import java.io.*;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Smoke — end-to-end sanity check for the whole repository.
 *
 *   jbang tests/Smoke.java            # build every entry point + run every project smoke
 *   jbang tests/Smoke.java --no-build # only the project smokes
 *   jbang tests/Smoke.java --recipe kiwi   # also: the recipe assembles, boots isolated and passes its cases
 *   jbang tests/Smoke.java --offline       # the setup (projects/t-kiwi) from the package cache only
 *
 * Stage 0 (setup): projects/t-kiwi from the kiwi and family recipes (tests/Setup.java) — the plugin tests and
 *                  the build stage compile the published plugins from there.
 *
 * Stage 1 (build): `jbang build` on every file carrying the JBang header — catches compile
 *                  errors in plugins that the kernel tests never load.
 * Stage 2 (run):   runs each demo project end-to-end (SimpleProject, PluginProject,
 *                  BlackboardProject, SupervisorProject, InterceptorsProject, ChatAI,
 *                  Agents, and a headless LogStorm auction check).
 *
 * Exit code 0 = all good. Logs of failed builds/runs are printed inline.
 */
public class Smoke {

    static final String HEADER       = "///usr/bin/env jbang";
    static final long   BUILD_TIMEOUT_MIN = 10;
    static final long   DEMO_TIMEOUT_MIN  = 5;

    record Demo(String name, String expected) {}

    static final List<Demo> DEMOS = List.of(
            new Demo("SimpleProject",       "received 10/10 items"),
            new Demo("PluginProject",       "All 10 items dispatched"),
            new Demo("BlackboardProject",   "Blackboard test complete"),
            new Demo("SupervisorProject",   "Supervision test complete"),
            new Demo("InterceptorsProject", "Idempotency & Collapsing successfully validated")
    );

    /** The recipe's application: built by the generator (which verifies it), then removed. */
    static boolean runRecipe(Path root, String[] args) {
        System.out.println("\n=== Recipe ===");
        RecipeApp.App app = null;
        try {
            app = RecipeApp.of(root, args, true);
            System.out.println("  OK    " + app.name() + ": assembled, booted isolated, cases passed");
            return true;
        } catch (Exception e) {
            System.out.println("  FAIL  recipe: " + e.getMessage());
            return false;
        } finally {
            if (app != null) app.remove();
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = findRoot();
        boolean ok = setup(root, List.of(args).contains("--offline"));

        if (!List.of(args).contains("--no-build")) ok &= buildAll(root);
        ok &= runDemos(root);
        ok &= runLogStormAuction(root);
        ok &= runConsoleSmoke(root, "ChatAI");
        ok &= runConsoleSmoke(root, "Agents");
        if (RecipeApp.named(args)) ok &= runRecipe(root, args);

        System.out.println(ok ? "\nSMOKE OK" : "\nSMOKE FAILED");
        System.exit(ok ? 0 : 1);
    }

    /**
     * Stage 0: projects/t-kiwi, the application the plugin tests compile against, built from the
     * kiwi recipe (jbang tests/Setup.java; kept when it already matches the recipe).
     */
    static boolean setup(Path root, boolean offline) throws Exception {
        System.out.println("[SMOKE] Setup: projects/t-kiwi from the kiwi and family recipes...");
        var r = offline ? exec(root.toFile(), 20, Jbang.cmd("jbang", "tests/Setup.java", "--offline"))
                        : exec(root.toFile(), 20, Jbang.cmd("jbang", "tests/Setup.java"));
        System.out.println("  " + (r.ok() ? "OK  " : "FAIL") + "  " + r.output().lines().filter(l -> l.contains("t-kiwi")).reduce((a, b) -> b).orElse("").strip());
        if (!r.ok()) System.out.println(indent(r.output()));
        return r.ok();
    }

    static boolean buildAll(Path root) throws Exception {
        List<Path> entries;
        try (Stream<Path> walk = Files.walk(root)) {
            entries = walk.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.startsWith(root.resolve(".git")) && !p.startsWith(root.resolve("tests"))
                            && !p.startsWith(root.resolve("docs")))   // docs/examples: built by DocExamplesTests
                    .filter(p -> !isRuntimeData(root.relativize(p)))
                    .filter(Smoke::isEntryPoint)
                    .sorted().toList();
        }
        System.out.println("[SMOKE] Building " + entries.size() + " entry points...");
        int failures = 0;
        for (Path p : entries) {
            var r = exec(p.getParent().toFile(), BUILD_TIMEOUT_MIN, Jbang.cmd("jbang", "build", p.getFileName().toString()));
            System.out.println("  " + (r.ok() ? "OK  " : "FAIL") + "  " + root.relativize(p));
            if (!r.ok()) { failures++; System.out.println(indent(r.output())); }
        }
        return failures == 0;
    }

    static boolean runDemos(Path root) throws Exception {
        boolean allOk = true;
        for (Demo d : DEMOS) {
            System.out.println("[SMOKE] Running " + d.name() + "...");
            var r = exec(root.resolve("projects").resolve(d.name()).toFile(), DEMO_TIMEOUT_MIN, Jbang.cmd("jbang", "Start.java"));
            boolean ok = r.ok() && r.output().contains(d.expected());
            System.out.println("  " + (ok ? "OK  " : "FAIL") + "  " + d.name());
            if (!ok) { allOk = false; System.out.println(indent(r.output())); }
        }
        return allOk;
    }

    static boolean runLogStormAuction(Path root) throws Exception {
        System.out.println("[SMOKE] Running LogStorm auction (headless)...");
        Path logs = Files.createTempDirectory("mk8-smoke-logstorm");
        Path sock = Files.createTempDirectory("mk8-smoke-sock").resolve("k.sock");
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd("jbang", "Kernel.java",
                "--socket=" + sock, "--logs=" + logs, "--scan=" + root.resolve("projects/LogStorm"),
                "IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor", "LogInterceptor"))
                .directory(root.resolve("kernel").toFile())
                .redirectErrorStream(true)
                .redirectOutput(logs.resolve("kernel.log").toFile());
        pb.environment().put("MK8_SOCKET", sock.toString());
        Process k = pb.start();
        try {
            long deadline = System.currentTimeMillis() + 30_000;
            SocketChannel ch = null;
            while (System.currentTimeMillis() < deadline && ch == null) {
                if (Files.exists(sock)) {
                    try { ch = SocketChannel.open(UnixDomainSocketAddress.of(sock)); }
                    catch (IOException ignored) { Thread.sleep(100); }
                } else Thread.sleep(100);
            }
            if (ch == null) { System.out.println("  FAIL  LogStorm (kernel did not open socket)"); return false; }
            try (SocketChannel conn = ch) {
                OutputStream out = Channels.newOutputStream(conn);
                InputStream  in  = Channels.newInputStream(conn);
                writeFrame(out, frame("plugin.register", "{\\\"id\\\":\\\"smoke-client\\\",\\\"subscribes\\\":[]}", "smoke-client", null));
                String r1 = invokeRaw(out, in, "smoke-client", "log.process", "{\\\"service\\\":\\\"svc-api\\\",\\\"level\\\":\\\"INFO\\\",\\\"message\\\":\\\"warmup\\\"}");
                // The auction needs both: the second processor starts right after the first answer.
                for (int i = 0; i < 300 && !Files.readString(logs.resolve("kernel.log")).matches("(?s).*Registered: log\\.process \\S+ processor-thorough.*"); i++) Thread.sleep(100);
                String r2 = invokeRaw(out, in, "smoke-client", "log.process", "{\\\"service\\\":\\\"svc-api\\\",\\\"level\\\":\\\"WARN\\\",\\\"message\\\":\\\"auction\\\"}");
                String klog = Files.readString(logs.resolve("kernel.log"));
                boolean ok = r1 != null && r1.contains("capability.result") && r2 != null && r2.contains("capability.result")
                        && klog.contains("Bid from processor-fast") && klog.contains("Bid from processor-thorough");
                System.out.println("  " + (ok ? "OK  " : "FAIL") + "  LogStorm");
                if (!ok) System.out.println(indent(klog));
                return ok;
            }
        } finally {
            stopTree(k);
            Files.deleteIfExists(sock);
        }
    }

    static boolean runConsoleSmoke(Path root, String proj) throws Exception {
        System.out.println("[SMOKE] Running " + proj + " (/help + /quit)...");
        Process p = new ProcessBuilder(Jbang.cmd("jbang", "Start.java"))
                .directory(root.resolve("projects").resolve(proj).toFile())
                .redirectErrorStream(true).start();
        StringBuilder out = new StringBuilder();
        var ready = new java.util.concurrent.CountDownLatch(1);
        Thread reader = Thread.ofVirtual().start(() -> {
            try (var br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[256];
                for (int n; (n = br.read(buf)) != -1; ) {
                    String chunk = new String(buf, 0, n);
                    synchronized (out) { out.append(chunk); }
                    if (out.toString().contains("> ")) ready.countDown();
                }
            } catch (Exception ignored) {}
        });
        boolean ok = false;
        try {
            if (ready.await(35, TimeUnit.SECONDS)) {
                try (var w = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8)) {
                    w.write("/help\n"); w.flush();
                    Thread.sleep(300);
                    w.write("/quit\n"); w.flush();
                }
                if (p.waitFor(15, TimeUnit.SECONDS)) {
                    reader.join(2000);
                    String text = out.toString();
                    ok = p.exitValue() == 0 && text.contains("Commands: /help, /quit") && text.contains("Goodbye!");
                }
            }
        } finally {
            if (p.isAlive()) stopTree(p);
        }
        System.out.println("  " + (ok ? "OK  " : "FAIL") + "  " + proj);
        if (!ok) System.out.println(indent(out.toString()));
        return ok;
    }

    static String invokeRaw(OutputStream out, InputStream in, String src, String cap, String inputJson) throws Exception {
        String corr = UUID.randomUUID().toString();
        writeFrame(out, frame("capability.invoke", "{\\\"name\\\":\\\"" + cap + "\\\",\\\"input\\\":" + inputJson + "}", src, corr));
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            String f = readFrame(in);
            if (f == null) return null;
            if (f.contains(corr) && (f.contains("capability.result") || f.contains("capability.error"))) return f;
        }
        return null;
    }

    static String frame(String type, String escapedPayload, String source, String corrId) {
        return "{\"id\":\"" + UUID.randomUUID() + "\",\"type\":\"" + type + "\",\"payload\":\"" + escapedPayload
                + "\",\"source\":\"" + source + "\"" + (corrId != null ? ",\"correlationId\":\"" + corrId + "\"" : "") + "}";
    }

    static void writeFrame(OutputStream out, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        out.write(ByteBuffer.allocate(4).putInt(b.length).array());
        out.write(b);
        out.flush();
    }

    static String readFrame(InputStream in) throws IOException {
        byte[] hdr = in.readNBytes(4);
        if (hdr.length < 4) return null;
        int len = ByteBuffer.wrap(hdr).getInt();
        byte[] body = in.readNBytes(len);
        return body.length < len ? null : new String(body, StandardCharsets.UTF_8);
    }

    static void stopTree(Process p) {
        var all = Stream.concat(p.toHandle().descendants(), Stream.of(p.toHandle())).toList();
        all.forEach(ProcessHandle::destroy);
        all.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    record Result(boolean ok, String output) {}

    static Result exec(File dir, long timeoutMin, String... cmd) throws Exception {
        Path log = Files.createTempFile("mk8smoke", ".log");
        Process p = new ProcessBuilder(cmd).directory(dir)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean done = p.waitFor(timeoutMin, TimeUnit.MINUTES);
        if (!done) p.destroyForcibly();
        // Lenient decode: child tools may print in the OS code page (e.g. Windows messages).
        String out = new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8);
        Files.deleteIfExists(log);
        return new Result(done && p.exitValue() == 0, done ? out : out + "\n[timeout after " + timeoutMin + " min]");
    }

    /**
     * Runtime state a project writes inside its tree (sessions, proposals with a previous plugin
     * version, agent drafts, logs) and staging/hidden folders — the same folders the kernel scan
     * skips. Their .java files are copies or drafts, not entry points of the repository.
     */
    static boolean isRuntimeData(Path rel) {
        for (Path part : rel) {
            String s = part.toString();
            if (s.equals("data") || s.equals("workspace") || s.equals("scratch") || s.equals("logs")
                    || s.startsWith("_") || s.startsWith(".")) return true;
        }
        return false;
    }

    static boolean isEntryPoint(Path p) {
        try (var lines = Files.lines(p)) {
            return lines.findFirst().map(l -> l.startsWith(HEADER)).orElse(false);
        } catch (Exception e) {
            return false;
        }
    }

    static Path findRoot() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.exists(p.resolve("kernel/Kernel.java"))) return p;
        throw new IllegalStateException("run from inside the MK8 repository");
    }

    static String indent(String s) {
        String[] lines = s.strip().split("\\R");
        int from = Math.max(0, lines.length - 40);          // last 40 lines are enough to diagnose
        return String.join("\n", Arrays.stream(lines, from, lines.length).map(l -> "      | " + l).toList());
    }
}
