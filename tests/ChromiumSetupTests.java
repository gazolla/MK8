///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//SOURCES ../kernel/Jbang.java

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * ChromiumSetupTests — the setup step of the tools that drive Chromium (helpers/ChromiumSetup.java,
 * through tools/browser/BrowserSetup.java and tools/render/RenderSetup.java), run as the platform's
 * Onboard runs it. MK8_BROWSER points at nothing, so no browser starts and nothing is downloaded.
 *
 *   jbang tests/ChromiumSetupTests.java      (from the MK8 root)
 */
public class ChromiumSetupTests {

    static int passed = 0, failed = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body body) {
        try { body.run(); System.out.println("  PASS  " + name); passed++; }
        catch (Throwable t) { System.out.println("  FAIL  " + name + " -> " + t); t.printStackTrace(System.out); failed++; }
    }
    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }

    static final Path TOOLS = Path.of("projects/t-kiwi/tools").toAbsolutePath();

    public static void main(String[] args) throws Exception {
        test("browser and render declare the same step (id chromium), each with its own script", ChromiumSetupTests::declared);
        test("--check with no browser: exit 1 and how to get one", ChromiumSetupTests::checkWithout);
        test("no browser, owner says no: nothing downloaded, exit 0, how to get one later", ChromiumSetupTests::declined);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void declared() throws Exception {
        var m = new ObjectMapper();
        for (String[] t : List.of(new String[]{"tool-browser", "BrowserSetup.java"}, new String[]{"tool-render", "RenderSetup.java"})) {
            var setup = m.readTree(TOOLS.resolve(t[0]).resolve("plugin.json").toFile()).path("setup");
            check(setup.path("id").asText().equals("chromium"), t[0] + " id: " + setup);
            check(setup.path("command").toString().equals("[\"jbang\",\"" + t[1] + "\"]"), t[0] + " command: " + setup);
            check(Files.readString(TOOLS.resolve(t[0]).resolve(t[1])).contains("//SOURCES ChromiumSetup.java"), t[0] + " uses the helper (packaged beside it)");
        }
    }

    static void checkWithout() throws Exception {
        var r = run("tool-render", "RenderSetup.java", "", "--check");
        check(r.code == 1 && r.last.startsWith("no browser: install Edge or Chrome, set MK8_BROWSER"), "missing: " + r);
    }

    static void declined() throws Exception {
        var r = run("tool-browser", "BrowserSetup.java", "n\n");
        check(r.code == 0, "exit 0: " + r);
        check(r.out.contains("No browser found") && r.last.contains("Skipped") && r.last.contains("set MK8_BROWSER"), "said so: " + r);
        check(!r.out.contains("Downloading"), "nothing downloaded");
    }

    record Run(int code, String out, String last) {}

    static Run run(String tool, String script, String input, String... flags) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("jbang", script));
        cmd.addAll(List.of(flags));
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd(cmd.toArray(String[]::new))).directory(TOOLS.resolve(tool).toFile()).redirectErrorStream(true);
        pb.environment().put("MK8_BROWSER", Files.createTempDirectory("no-browser").resolve("chrome.exe").toString());
        Process p = pb.start();
        try (var w = p.getOutputStream()) { w.write(input.getBytes(StandardCharsets.UTF_8)); }
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));   // a piped JVM writes natively
        int code = p.waitFor();
        String last = out.lines().filter(l -> !l.isBlank() && !l.startsWith("[jbang]") && !l.startsWith("WARNING:"))
                .reduce((a, b) -> b).orElse("").replaceFirst("^\\[\\d{4}-[^\\]]*\\]\\s*", "").strip();
        return new Run(code, out, last);
    }
}
