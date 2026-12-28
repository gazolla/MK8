///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../launcher/Dev.java
//SOURCES ../launcher/Stop.java
//SOURCES ../launcher/New.java
//SOURCES ../launcher/TeamReport.java

import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * DevTests — the launcher's commands around a running system: dev (which flags boot one, which only
 * wait, how it gives up), health (its exit code) and stop (only the system on this socket).
 * Platform level: no LLM, private sockets only. Run: jbang tests/DevTests.java
 */
public class DevTests {

    static final Path ROOT = Path.of(System.getProperty("user.dir")).getFileName().toString().equals("tests")
            ? Path.of("..") : Path.of(".");
    static int passed, failed;

    public static void main(String[] a) throws Exception {
        test("--wait-ready alone only waits; an action boots when nothing is up", DevTests::flags);
        test("--wait-ready with nothing up: times out, boots nothing, leaves no socket", DevTests::waitsWithoutBooting);
        test("a flag without its value says so, with the usage", DevTests::missingValues);
        test("dev and health answer in time on a silent kernel, and the exit code tells", DevTests::silentKernel);
        test("health with nothing up: exit 1, and how to start", DevTests::healthWithoutKernel);
        test("stop: a pid the system reused is left alone; Boot's own is stopped", DevTests::stopChecksThePid);
        test("stop: with Boot dead, only the kernel on this socket", DevTests::stopFindsTheOrphan);
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void flags() {
        check(Dev.Args.parse(new String[]{"--wait-ready"}).onlyWaits(), "--wait-ready alone");
        check(Dev.Args.parse(new String[]{"--wait-ready", "--timeout", "5"}).onlyWaits(), "with a timeout");
        check(!Dev.Args.parse(new String[]{"--wait-ready", "--prompt", "hi"}).onlyWaits(), "with a prompt it may boot");
        check(!Dev.Args.parse(new String[]{"--assert-capability", "x.y"}).onlyWaits(), "an assert may boot");
        check(!Dev.Args.parse(new String[]{"--invoke", "x.y", "{}"}).onlyWaits(), "an invoke may boot");
    }

    /** A private socket nobody listens on: Dev must wait, give up, and never start a kernel there. */
    static void waitsWithoutBooting() throws Exception {
        Path dir = Files.createTempDirectory("devtest"), sock = dir.resolve("kernel.sock");
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd("jbang", ROOT.resolve("launcher/Dev.java").toString(),
                "--app", "t-kiwi", "--wait-ready", "--timeout", "3")).directory(ROOT.toFile()).redirectErrorStream(true);
        pb.environment().put("MK8_SOCKET", sock.toString());
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        check(p.waitFor(180, TimeUnit.SECONDS), "Dev did not end");
        check(p.exitValue() != 0, "exit 0 though nothing came up:\n" + out);
        check(out.contains("did not appear"), "no timeout message:\n" + out);
        check(!out.contains("[BOOT]"), "it booted a system:\n" + out);
        check(!Files.exists(sock), "a socket was left at " + sock);
    }

    static void missingValues() throws Exception {
        for (String[] a : new String[][]{{"--prompt"}, {"--invoke"}, {"--assert-capability"}, {"--timeout"},
                {"--prompt", "--timeout", "5"}, {"--wait-ready", "--timeout", "soon"}}) {
            try { Dev.Args.parse(a); check(false, "accepted " + List.of(a)); }
            catch (IllegalArgumentException e) { check(e.getMessage().contains("--") && !(e instanceof NumberFormatException), "" + e); }
        }
        check(Dev.Args.parse(new String[]{"--invoke", "x.y", "--timeout", "5"}).invokeInput == null, "the JSON is optional");
        for (String cmd : List.of("dev --prompt", "new --recipe-file", "report --since")) {
            var c = run(Files.createTempDirectory("devtest").resolve("k.sock"), "launcher/mk8.java", cmd.split(" "));
            check(c.exit == 2 && c.out.contains("usage") && c.out.contains(cmd.split(" ")[1]) && !c.out.contains("Exception"),
                    cmd + ": exit " + c.exit + "\n" + c.out);
        }
    }

    /** A kernel that answers only the capability list: a prompt or an invoke gets nothing, and no traffic wakes the client. */
    static void silentKernel() throws Exception {
        Path sock = Files.createTempDirectory("devtest").resolve("k.sock");
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(sock));
            Thread.ofPlatform().daemon().start(() -> { try { while (true) { var ch = server.accept(); Thread.ofPlatform().daemon().start(() -> answerList(ch)); } } catch (Exception ignored) {} });
            for (String[] a : new String[][]{{"--invoke", "x.y", "{}"}, {"--prompt", "hi"}}) {
                String[] all = new String[a.length + 4];
                all[0] = "--app"; all[1] = "t-kiwi"; System.arraycopy(a, 0, all, 2, a.length);
                all[a.length + 2] = "--timeout"; all[a.length + 3] = "2";
                var c = run(sock, "launcher/Dev.java", all);
                check(c.exit == 1 && c.out.contains("Timeout"), a[0] + ": exit " + c.exit + "\n" + c.out);
            }
            var h = run(sock, "launcher/Health.java", "--app", "t-kiwi");
            check(h.exit == 0 && h.out.contains("chat.respond"), "health with a kernel: exit " + h.exit + "\n" + h.out);
        }
    }

    static void answerList(SocketChannel ch) {
        try (ch) {
            var in = Channels.newInputStream(ch); var out = Channels.newOutputStream(ch);
            for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
                var e = KernelEvent.MAPPER.readValue(f, KernelEvent.class);
                if (!e.type().equals("capability.invoke") || !e.payload().contains("system.capability.list")) continue;
                String list = "[{\"capability\":\"chat.respond\",\"provider\":\"assistant\",\"live\":true}]";
                KernelEvent.writeFrame(out, KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.result",
                        KernelEvent.MAPPER.writeValueAsString(Map.of("result", list)), "kernel", e.correlationId(), null)));
            }
        } catch (Exception ignored) {}
    }

    static void healthWithoutKernel() throws Exception {
        var c = run(Files.createTempDirectory("devtest").resolve("k.sock"), "launcher/Health.java", "--app", "t-kiwi");
        check(c.exit == 1, "exit " + c.exit + "\n" + c.out);
        check(c.out.contains("jbang mk8 start t-kiwi") && c.out.contains("workspace/"), "says how to start, and still shows the rest:\n" + c.out);
    }

    /** The pid file outlives a crash; by then the number may belong to someone else's program. */
    static void stopChecksThePid() throws Exception {
        Path pid = Files.createTempDirectory("devtest").resolve("k.sock.pid");
        Process other = sleeper();
        try {
            Files.writeString(pid, "" + other.pid());
            Files.setLastModifiedTime(pid, FileTime.fromMillis(System.currentTimeMillis() - 3_600_000));   // written before it started
            check(Stop.stopBootTree(pid) == 0, "counted as stopped");
            check(!other.waitFor(1, TimeUnit.SECONDS), "a program started after the file was written is not Boot");
            check(!Files.exists(pid), "the stale file is removed");
            Files.writeString(pid, "not a number");
            check(Stop.stopBootTree(pid) == 0 && !Files.exists(pid), "a broken file is only removed");
            Files.writeString(pid, "" + other.pid());
            check(Stop.stopBootTree(pid) >= 1 && other.waitFor(5, TimeUnit.SECONDS), "the one that wrote it is stopped");
        } finally { other.destroyForcibly(); }
    }

    /**
     * A kernel whose Boot died, beside a second kernel on its own socket and a program that merely
     * has "Kernel.java" among its arguments: stop ends the first, and nothing else.
     */
    static void stopFindsTheOrphan() throws Exception {
        Path a = Files.createTempDirectory("devtest").resolve("k.sock"), b = Files.createTempDirectory("devtest").resolve("k.sock");
        Process bystander = sleeper("Kernel.java", "Agent.java");
        Process ka = null, kb = null;
        try {
            ka = kernel(a);
            Thread.sleep(3_000);                                 // the second one starts clearly after the first's socket
            kb = kernel(b);
            check(Stop.stopKernelOn(b, 60_000) == 0 && KernelSocket.isAlive(a) && KernelSocket.isAlive(b),
                    "two kernels could be the one: nothing is stopped");
            Files.writeString(a.resolveSibling("k.sock.pid"), "" + bystander.pid());            // Boot's old number, reused
            Files.setLastModifiedTime(a.resolveSibling("k.sock.pid"), FileTime.fromMillis(System.currentTimeMillis() - 3_600_000));
            var c = run(a, "launcher/Stop.java");
            check(c.exit == 0 && !KernelSocket.isAlive(a) && !Files.exists(a), "the kernel on this socket is stopped: exit " + c.exit + "\n" + c.out);
            check(KernelSocket.isAlive(b), "the kernel on another socket goes on:\n" + c.out);
            check(bystander.isAlive(), "a program that only names Kernel.java goes on:\n" + c.out);
            c = run(a, "launcher/Stop.java");
            check(c.exit == 0 && c.out.contains("No MK8 process") && KernelSocket.isAlive(b) && bystander.isAlive(), "nothing there: nothing stopped\n" + c.out);
        } finally {
            for (Process p : new Process[]{ka, kb, bystander}) if (p != null) ProcessTree.stop(p, 2_000);
        }
    }

    static Process kernel(Path sock) throws Exception {
        Path scan = Files.createTempDirectory("devtest-app");
        var pb = new ProcessBuilder(Jbang.cmd("jbang", "Kernel.java", "--scan=" + scan, "--logs=" + scan, "CapabilityInterceptor", "PluginInterceptor"))
                .directory(ROOT.resolve("kernel").toFile()).redirectErrorStream(true).redirectOutput(scan.resolve("out.txt").toFile());
        pb.environment().put("MK8_SOCKET", sock.toString());
        Process p = pb.start();
        check(KernelSocket.awaitAlive(sock, 60_000), "the test kernel did not start: " + text(scan.resolve("out.txt")));
        return p;
    }

    static Process sleeper(String... args) throws Exception {
        Path src = Files.createTempDirectory("devtest").resolve("Sleeper.java");
        Files.writeString(src, "class Sleeper { public static void main(String[] a) throws Exception { Thread.sleep(120_000); } }");
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), src.toString()));
        cmd.addAll(List.of(args));
        return new ProcessBuilder(cmd).start();
    }

    record Ran(int exit, String out) {}

    /** A launcher command on a private socket, ended after 60 s (it hung). */
    static Ran run(Path sock, String script, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("jbang", ROOT.resolve(script).toString()));
        cmd.addAll(List.of(args));
        Path out = Files.createTempFile("devtest", ".txt");
        var pb = new ProcessBuilder(Jbang.cmd(cmd.toArray(String[]::new))).directory(ROOT.toFile()).redirectErrorStream(true).redirectOutput(out.toFile());
        pb.environment().put("MK8_SOCKET", sock.toString());
        Process p = pb.start();
        boolean ended = p.waitFor(60, TimeUnit.SECONDS);
        if (!ended) ProcessTree.stop(p, 1_000);
        return new Ran(ended ? p.exitValue() : -1, text(out));
    }

    /** What a command printed, in whatever encoding the console has: the checks read only its ASCII. */
    static String text(Path f) throws IOException { return Files.readString(f, java.nio.charset.StandardCharsets.ISO_8859_1); }

    static void check(boolean c, String what) { if (!c) throw new AssertionError(what); }
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); passed++; System.out.println("  OK    " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " — " + t.getMessage()); }
    }
}
