// Shared launcher file — included via //SOURCES by the launcher tools and mk8.java. No JBang header.

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * App — which MK8 application a launcher command acts on: a folder under {@code <MK8>/projects/}
 * holding its plugins in agents/, system/ and tools/.
 *
 * Named with {@code --app <name>} (or {@code --app=<name>}); without it, the application whose folder
 * the command runs in. The MK8 root is the nearest folder upward with kernel/Kernel.java.
 */
final class App {

    private App() {}

    static final List<String> PLUGIN_FOLDERS = List.of("agents", "system", "tools");

    /** The MK8 root above {@code from}, or null. */
    static Path mk8Root(Path from) {
        for (Path p = from.toAbsolutePath().normalize(); p != null; p = p.getParent())
            if (Files.isRegularFile(p.resolve("kernel/Kernel.java"))) return p;
        return null;
    }

    /** The value of --app, or null. */
    static String named(String[] args) {
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--app=")) return args[i].substring(6);
            if (args[i].equals("--app") && i + 1 < args.length) return args[i + 1];
        }
        return null;
    }

    /** The value after the flag at {@code i}; a flag at the end, or followed by another one, has none. */
    static String value(String[] args, int i) {
        if (i + 1 >= args.length || args[i + 1].startsWith("--"))
            throw new IllegalArgumentException(args[i] + " needs a value");
        return args[i + 1];
    }

    /** The arguments without --app and its value (what the command itself reads). */
    static String[] withoutApp(String[] args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--app=")) continue;
            if (args[i].equals("--app")) { i++; continue; }
            out.add(args[i]);
        }
        return out.toArray(String[]::new);
    }

    /** Whether {@code dir} holds an MK8 application (one of agents/, system/, tools/). */
    static boolean isApp(Path dir) {
        return PLUGIN_FOLDERS.stream().anyMatch(f -> Files.isDirectory(dir.resolve(f)));
    }

    /** The applications under projects/, by folder name. */
    static List<String> list(Path root) {
        try (Stream<Path> s = Files.list(root.resolve("projects"))) {
            return s.filter(Files::isDirectory).filter(App::isApp).map(p -> p.getFileName().toString())
                    .filter(n -> !n.startsWith("_") && !n.startsWith(".")).sorted().toList();     // _new-<name>: being built
        } catch (Exception e) { return List.of(); }
    }

    /** "name", or "name  (recipe kiwi@1.0.0)" for one the generator made (its app.json). */
    static String describe(Path root, String name) {
        try {
            String json = Files.readString(root.resolve("projects").resolve(name).resolve("app.json"));
            var m = java.util.regex.Pattern.compile("\"recipe\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
            return m.find() ? String.format("%-24s (recipe %s)", name, m.group(1)) : name;
        } catch (Exception e) { return name; }
    }

    /**
     * The application's folder: --app, else the one the current directory is in. Throws with the
     * list of applications when neither names one.
     */
    static Path dir(Path root, String[] args) {
        String name = named(args);
        if (name != null) {
            if (name.isBlank() || name.contains("/") || name.contains("\\") || name.startsWith("."))
                throw new IllegalArgumentException("--app takes the name of a folder under projects/, not a path: '" + name + "'");
            Path d = root.resolve("projects").resolve(name);
            if (!isApp(d)) throw new IllegalArgumentException("no application '" + name + "' under " + root.resolve("projects")
                    + " (applications: " + String.join(", ", list(root)) + ")");
            return d;
        }
        Path projects = root.resolve("projects").toAbsolutePath().normalize();
        Path cwd = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (cwd.startsWith(projects) && cwd.getNameCount() > projects.getNameCount()) {
            Path d = projects.resolve(cwd.getName(projects.getNameCount()));
            if (isApp(d)) return d;
        }
        throw new IllegalArgumentException("name the application with --app <name> (applications: " + String.join(", ", list(root)) + ")");
    }

    /**
     * The platform's helpers (launcher/template/helpers: KernelClient, SecretClient, Net, Workspace)
     * are the platform's, not the application's: copied by `mk8 new`, and brought up to date here at
     * every start, so an application made by an older platform compiles the plugins made for this
     * one. Only a file that differs is written. Returns the names updated.
     */
    static List<String> syncHelpers(Path root, Path app) throws java.io.IOException {
        Path from = root.resolve("launcher/template/helpers"), to = app.resolve("helpers");
        List<String> updated = new ArrayList<>();
        if (!Files.isDirectory(from)) return updated;
        Files.createDirectories(to);
        try (Stream<Path> s = Files.list(from)) {
            for (Path h : s.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                Path target = to.resolve(h.getFileName().toString());
                if (Files.isRegularFile(target) && Files.mismatch(h, target) == -1) continue;
                Files.copy(h, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                updated.add(h.getFileName().toString());
            }
        }
        return updated;
    }
}
