///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+

import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Smoke — end-to-end sanity check for the whole repository.
 *
 *   jbang tests/Smoke.java            # build every entry point + run the InterceptorsProject demo
 *   jbang tests/Smoke.java --no-build # only the demo run
 *
 * Stage 1 (build): `jbang build` on every file carrying the JBang header — catches compile
 *                  errors in plugins that the kernel tests never load.
 * Stage 2 (run):   boots InterceptorsProject (Kernel + 3 plugins) and expects the demo to
 *                  validate idempotency + single-flight collapsing end-to-end.
 *
 * Exit code 0 = all good. Logs of failed builds are printed inline.
 */
public class Smoke {

    static final String HEADER       = "///usr/bin/env jbang";
    static final String DEMO_SUCCESS = "Idempotency & Collapsing successfully validated";
    static final long   BUILD_TIMEOUT_MIN = 10;
    static final long   DEMO_TIMEOUT_MIN  = 5;
    static final boolean WINDOWS = System.getProperty("os.name").toLowerCase().contains("win");
    // ProcessBuilder does not resolve .cmd shims on Windows.
    static final String  JBANG   = WINDOWS ? "jbang.cmd" : "jbang";

    public static void main(String[] args) throws Exception {
        Path root = findRoot();
        boolean ok = true;

        if (!List.of(args).contains("--no-build")) ok &= buildAll(root);
        ok &= runDemo(root);

        System.out.println(ok ? "\nSMOKE OK" : "\nSMOKE FAILED");
        System.exit(ok ? 0 : 1);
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
            var r = exec(p.getParent().toFile(), BUILD_TIMEOUT_MIN, JBANG, "build", p.getFileName().toString());
            System.out.println("  " + (r.ok() ? "OK  " : "FAIL") + "  " + root.relativize(p));
            if (!r.ok()) { failures++; System.out.println(indent(r.output())); }
        }
        return failures == 0;
    }

    static boolean runDemo(Path root) throws Exception {
        System.out.println("[SMOKE] Running InterceptorsProject demo...");
        var r = exec(root.resolve("projects/InterceptorsProject").toFile(), DEMO_TIMEOUT_MIN, JBANG, "Start.java");
        boolean ok = r.ok() && r.output().contains(DEMO_SUCCESS);
        System.out.println("  " + (ok ? "OK  " : "FAIL") + "  InterceptorsProject");
        if (!ok) System.out.println(indent(r.output()));
        return ok;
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
