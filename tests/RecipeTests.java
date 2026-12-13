///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//SOURCES ../helpers/Recipe.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;

/**
 * RecipeTests — the recipe format (helpers/Recipe.java): what an application is made of, as data.
 * Platform level: no application, no kernel. Run: jbang tests/RecipeTests.java
 */
public class RecipeTests {

    static final ObjectMapper M = new ObjectMapper();
    static final Path ROOT = Path.of(System.getProperty("user.dir")).getFileName().toString().equals("tests")
            ? Path.of("..") : Path.of(".");
    static int passed, failed;

    public static void main(String[] a) throws Exception {
        test("the official kiwi recipe (test copy) is valid; its plugins are the Kiwi's", RecipeTests::kiwiRecipe);
        test("required fields; versions; plugins as id@version, once each",      RecipeTests::fields);
        test("unknown fields refused: no script, URL or secret rides along",      RecipeTests::unknownRefused);
        test("frontDoor must be one of the plugins; optional",                     RecipeTests::frontDoor);
        test("application names: the plugin id rule",                              RecipeTests::names);
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static ObjectNode valid() throws Exception {
        return (ObjectNode) M.readTree("""
            {"recipe":"mini","version":"1.0.0","description":"A tiny app.","platform":">=1.0.0",
             "plugins":["vault@1.0.0","assistant@1.2.0"],"frontDoor":"assistant"}""");
    }

    static void kiwiRecipe() throws Exception {
        JsonNode kiwi = M.readTree(Files.readString(ROOT.resolve("recipes/kiwi.json")));
        check(Recipe.problems(kiwi).isEmpty(), "problems: " + Recipe.problems(kiwi));
        List<String> p = new ArrayList<>();
        Set<String> ids = Recipe.plugins(kiwi, p).keySet();
        for (String core : List.of("vault", "plugin-installer", "mk8-registry", "workflow", "context", "assistant"))
            check(ids.contains(core), "kiwi has " + core);
        check(!ids.contains("conversor-km-milhas"), "a test plugin of one instance is not in the recipe");
    }

    static void fields() throws Exception {
        check(Recipe.problems(valid()).isEmpty(), "valid: " + Recipe.problems(valid()));
        ObjectNode r = valid(); r.remove("description");
        check(has(Recipe.problems(r), "description is required"), "description");
        r = valid(); r.put("version", "1.0");
        check(has(Recipe.problems(r), "version must be"), "version");
        r = valid(); r.put("platform", "latest");
        check(has(Recipe.problems(r), "platform must be"), "platform");
        r = valid(); r.put("recipe", "Kiwi!");
        check(has(Recipe.problems(r), "recipe must be"), "name");
        r = valid(); r.putArray("plugins").add("vault").add("xy@1.0.0").add("xy@2.0.0");
        List<String> p = Recipe.problems(r);
        check(has(p, "'vault' is not \"id@version\"") && has(p, "xy is listed twice"), "plugins: " + p);
        r = valid(); r.putArray("plugins");
        check(has(Recipe.problems(r), "at least one"), "empty plugins");
        r = valid(); r.put("description", "x".repeat(Recipe.DESCRIPTION_MAX + 1));
        check(has(Recipe.problems(r), "longer than"), "long description");
        check(has(Recipe.problems(M.readTree("[]")), "JSON object"), "not an object");
    }

    static void unknownRefused() throws Exception {
        for (String f : List.of("script", "postInstall", "url", "secrets")) {
            ObjectNode r = valid(); r.put(f, "x");
            check(has(Recipe.problems(r), "unknown field '" + f + "'"), f);
        }
    }

    static void frontDoor() throws Exception {
        ObjectNode r = valid(); r.put("frontDoor", "steward");
        check(has(Recipe.problems(r), "frontDoor 'steward' is not one of"), "outside the plugins");
        r = valid(); r.remove("frontDoor");
        check(Recipe.problems(r).isEmpty(), "no front door is fine (an app of routines)");
    }

    static void names() {
        check(Recipe.validName("meu-kiwi") && Recipe.validName("k2"), "good names");
        for (String bad : new String[]{"Meu", "-x", "a", "x/y", "..", "a b", null}) check(!Recipe.validName(bad), "bad: " + bad);
    }

    static boolean has(List<String> problems, String part) { return problems.stream().anyMatch(x -> x.contains(part)); }
    static void check(boolean c, String what) { if (!c) throw new AssertionError(what); }
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); passed++; System.out.println("  OK    " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " — " + t.getMessage()); }
    }
}
