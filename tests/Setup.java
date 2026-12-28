///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../launcher/New.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Setup — the application the plugin tests compile against: projects/t-kiwi, built by the generator,
 * with the published plugins, from the union of the recipes the tests cover — kiwi and family
 * (recipes/kiwi.json, recipes/family.json, the test copies): a plugin in both must be pinned alike.
 *
 *   jbang tests/Setup.java              build it, or keep it when it already matches the recipe and the template
 *   jbang tests/Setup.java --offline    from the package cache only
 *   jbang tests/Setup.java --force      build it again
 *
 * The plugin tests name its files (//SOURCES ../projects/t-kiwi/…): run this first. Smoke does,
 * as its first stage. projects/t-kiwi is not versioned and can be removed at any time.
 */
public class Setup {

    static final String APP = "t-kiwi";

    public static void main(String[] args) throws Exception {
        System.setProperty("mk8.logging.redirected", "true");
        boolean offline = false, force = false;
        for (String a : args) {
            if (a.equals("--offline")) offline = true;
            else if (a.equals("--force")) force = true;
            else { System.err.println("usage: jbang tests/Setup.java [--offline] [--force]"); System.exit(2); }
        }
        Path root = App.mk8Root(Path.of(System.getProperty("user.dir")));
        if (root == null) { System.err.println("run inside the MK8 folder"); System.exit(2); }
        try {
            System.out.println(ensure(root, offline, force));
        } catch (New.Problem p) {
            System.err.println("✗ " + p.getMessage());
            System.exit(1);
        }
    }

    /** Builds projects/t-kiwi unless it already holds exactly the recipe's plugins. */
    static String ensure(Path root, boolean offline, boolean force) throws Exception {
        Path app = root.resolve("projects").resolve(APP);
        JsonNode recipe = union(root);
        if (!force && matches(app, recipe) && sameTemplate(root, app)) return "✓ projects/" + APP + " is up to date (" + label(recipe) + ")";
        if (Files.exists(app)) RegistryClient.deleteTree(app);
        New.build(root, recipe, "the union of " + String.join(" and ", RECIPES), APP, offline, false);
        shareHelper(app, "PqTls.java");
        shareHelper(app, "JsonFile.java");
        return "✓ projects/" + APP + " built from " + label(recipe) + " (" + String.join(" + ", RECIPES) + ")";
    }

    /**
     * A helper that several packages carry becomes one, in helpers/: a test compiles plugins together
     * (ToolsTests), and the same class twice does not compile. Copies that differ are left alone.
     */
    static void shareHelper(Path app, String name) throws Exception {
        java.util.List<Path> copies;
        try (var w = Files.walk(app)) { copies = w.filter(p -> p.endsWith(name)).toList(); }
        for (Path c : copies) if (Files.mismatch(copies.getFirst(), c) >= 0) return;
        for (Path c : copies) {
            try (var s = Files.list(c.getParent())) {
                for (Path j : s.filter(p -> p.toString().endsWith(".java")).toList())
                    Files.writeString(j, Files.readString(j).replace("//SOURCES " + name, "//SOURCES ../../helpers/" + name));
            }
            Files.move(c, app.resolve("helpers").resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The recipes whose plugins the tests compile against. */
    static final java.util.List<String> RECIPES = java.util.List.of("kiwi", "family");

    /** One recipe, "t-kiwi", with every plugin of RECIPES (the first's version, frontDoor and platform). */
    static JsonNode union(Path root) throws Exception {
        java.util.Map<String, String> pinned = new java.util.TreeMap<>();
        com.fasterxml.jackson.databind.node.ObjectNode u = null;
        for (String name : RECIPES) {
            JsonNode r = KernelEvent.MAPPER.readTree(root.resolve("recipes/" + name + ".json").toFile());
            if (u == null) u = ((com.fasterxml.jackson.databind.node.ObjectNode) r.deepCopy()).put("recipe", APP);
            for (JsonNode pv : r.path("plugins")) {
                String id = pv.asText().substring(0, pv.asText().lastIndexOf('@')), v = pv.asText().substring(pv.asText().lastIndexOf('@') + 1);
                String before = pinned.putIfAbsent(id, v);
                if (before != null && !before.equals(v))
                    throw new New.Problem(id + " is " + before + " in one recipe and " + v + " in " + name + ": pin it alike");
            }
        }
        var list = u.putArray("plugins");
        pinned.forEach((id, v) -> list.add(id + "@" + v));
        return u;
    }

    static String label(JsonNode recipe) {
        return recipe.path("recipe").asText() + "@" + recipe.path("version").asText();
    }

    /** Its Start.java is the current template's: a changed template rebuilds the app. */
    static boolean sameTemplate(Path root, Path app) throws Exception {
        Path start = app.resolve("Start.java");
        if (!Files.isRegularFile(start)) return false;
        String template = Files.readString(root.resolve("launcher/template/Start.java")).replace("__APP__", APP);
        return template.replace("\r\n", "\n").equals(Files.readString(start).replace("\r\n", "\n"));
    }

    /** The app exists, came from this recipe, and has each of its plugins at the pinned version. */
    static boolean matches(Path app, JsonNode recipe) throws Exception {
        Path meta = app.resolve("app.json");
        if (!Files.isRegularFile(meta)) return false;
        JsonNode m = KernelEvent.MAPPER.readTree(meta.toFile());
        if (!label(recipe).equals(m.path("recipe").asText())) return false;
        for (Map.Entry<String, String> e : Recipe.plugins(recipe, new java.util.ArrayList<>()).entrySet()) {
            if (!e.getValue().equals(m.path("plugins").path(e.getKey()).path("version").asText())) return false;
            if (Plugins.find(app, e.getKey()) == null) return false;
        }
        return true;
    }
}
