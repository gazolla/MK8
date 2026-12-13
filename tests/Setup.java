///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../launcher/New.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Setup — the application the plugin tests compile against: projects/t-kiwi, built from the kiwi
 * recipe (recipes/kiwi.json, the test copy) by the generator, with the published plugins.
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
        Path recipeFile = root.resolve("recipes/kiwi.json"), app = root.resolve("projects").resolve(APP);
        JsonNode recipe = KernelEvent.MAPPER.readTree(recipeFile.toFile());
        if (!force && matches(app, recipe) && sameTemplate(root, app)) return "✓ projects/" + APP + " is up to date (" + label(recipe) + ")";
        if (Files.exists(app)) RegistryClient.deleteTree(app);
        New.build(root, recipeFile, APP, offline, false);
        return "✓ projects/" + APP + " built from " + label(recipe);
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
