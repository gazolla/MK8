///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../launcher/Dev.java

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * DevTests — the headless launcher (launcher/Dev.java): which flags boot a system and which only
 * wait for one. Platform level: no LLM. Run: jbang tests/DevTests.java
 */
public class DevTests {

    static final Path ROOT = Path.of(System.getProperty("user.dir")).getFileName().toString().equals("tests")
            ? Path.of("..") : Path.of(".");
    static int passed, failed;

    public static void main(String[] a) throws Exception {
        test("--wait-ready alone only waits; an action boots when nothing is up", DevTests::flags);
        test("--wait-ready with nothing up: times out, boots nothing, leaves no socket", DevTests::waitsWithoutBooting);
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
        ProcessBuilder pb = new ProcessBuilder(jbang(), ROOT.resolve("launcher/Dev.java").toString(),
                "--app", "t-kiwi", "--wait-ready", "--timeout", "3").directory(ROOT.toFile()).redirectErrorStream(true);
        pb.environment().put("MK8_SOCKET", sock.toString());
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        check(p.waitFor(180, TimeUnit.SECONDS), "Dev did not end");
        check(p.exitValue() != 0, "exit 0 though nothing came up:\n" + out);
        check(out.contains("did not appear"), "no timeout message:\n" + out);
        check(!out.contains("[BOOT]"), "it booted a system:\n" + out);
        check(!Files.exists(sock), "a socket was left at " + sock);
    }

    static String jbang() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "jbang.cmd" : "jbang";
    }

    static void check(boolean c, String what) { if (!c) throw new AssertionError(what); }
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); passed++; System.out.println("  OK    " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " — " + t.getMessage()); }
    }
}
