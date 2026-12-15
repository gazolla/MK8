// Shared test file — included via //SOURCES by the integration tests (Smoke, RoutingEval,
// AgentPluginsTests). No JBang header. Needs ../kernel/Jbang.java beside it.

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * RecipeApp — which application an integration test runs on.
 *
 *   (no flag)              projects/t-kiwi (jbang tests/Setup.java builds it from the kiwi and family recipes)
 *   --recipe <name>        an application built from recipes/<name>.json by the generator
 *   --recipe-file <file>   the same, from a recipe file
 *
 * A built application lives in projects/t-<recipe>-<n>/ for the run only: removed at the end
 * (and at exit, should the test end early). "The integration test is the assembly test": if the
 * recipe does not assemble and verify, the test does not run.
 */
final class RecipeApp {

    private RecipeApp() {}

    /** The application's folder under projects/, and whether the test made it. */
    record App(Path dir, String name, boolean built) {
        /** Removes a built application (a no-op for projects/t-kiwi). */
        void remove() {
            if (!built || !Files.exists(dir)) return;
            try (var w = Files.walk(dir)) { for (Path p : w.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
            catch (Exception e) { System.out.println("[RECIPE] could not remove " + dir + ": " + e.getMessage()); }
        }
    }

    /**
     * From the arguments: projects/t-kiwi, or a new application built from the recipe they name
     * ({@code verify}: the generator's isolated boot and regression cases run too).
     */
    static App of(Path root, String[] args, boolean verify) throws Exception {
        String recipe = null, file = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--recipe") && i + 1 < args.length) recipe = args[++i];
            else if (args[i].startsWith("--recipe=")) recipe = args[i].substring(9);
            else if (args[i].equals("--recipe-file") && i + 1 < args.length) file = args[++i];
            else if (args[i].startsWith("--recipe-file=")) file = args[i].substring(14);
        }
        if (recipe == null && file == null) return new App(root.resolve("projects/t-kiwi"), "t-kiwi", false);
        Path f = file != null ? Path.of(file) : root.resolve("recipes").resolve(recipe + ".json");
        String label = f.getFileName().toString().replaceAll("\\.json$", "").replaceAll("[^a-z0-9-]", "");
        String name = "t-" + (label.isEmpty() ? "recipe" : label) + "-" + (ProcessHandle.current().pid() % 100000);
        System.out.println("[RECIPE] Building " + name + " from " + f + (verify ? " (verified)" : ""));
        // The generator as a command (jbang mk8 new), so a test does not compile it in.
        List<String> cmd = new ArrayList<>(List.of("jbang", root.resolve("launcher/mk8.java").toString(), "new",
                "--recipe-file", f.toAbsolutePath().toString(), name, "--no-onboard"));
        if (!verify) cmd.add("--no-verify");
        Process p = new ProcessBuilder(Jbang.cmd(cmd.toArray(String[]::new))).directory(root.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(),          // a piped JVM writes in the native encoding
                java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));
        if (p.waitFor() != 0) {
            String tail = out.length() > 2500 ? "…" + out.substring(out.length() - 2500) : out;
            throw new IllegalStateException("the recipe " + f.getFileName() + " did not assemble:\n" + tail);
        }
        out.lines().filter(l -> l.matches(".*(Recipe |Assembled|compiles|registered|cases pass|is ready).*"))
                .forEach(l -> System.out.println("[RECIPE] " + l.strip()));
        App app = new App(root.resolve("projects").resolve(name), name, true);
        Runtime.getRuntime().addShutdownHook(new Thread(app::remove));
        return app;
    }

    /** The arguments without --recipe / --recipe-file (what the test itself reads). */
    static String[] rest(String[] args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--recipe") || args[i].equals("--recipe-file")) { i++; continue; }
            if (args[i].startsWith("--recipe=") || args[i].startsWith("--recipe-file=")) continue;
            out.add(args[i]);
        }
        return out.toArray(String[]::new);
    }

    static boolean named(String[] args) {
        for (String a : args) if (a.startsWith("--recipe")) return true;
        return false;
    }

    static Path mk8Root() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.isRegularFile(p.resolve("kernel/Kernel.java"))) return p;
        throw new IllegalStateException("run from inside the MK8 repository");
    }
}
