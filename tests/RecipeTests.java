///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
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
        test("the family recipe: the kiwi's curated for a household, with the family", RecipeTests::familyRecipe);
        test("the kiwi-base recipe: a clean Kiwi to grow from, the assistant and the researcher", RecipeTests::kiwiBaseRecipe);
        test("each official recipe has its manual (recipes/<name>.md): the site's limits, every plugin named", RecipeTests::manuals);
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

    static void familyRecipe() throws Exception {
        JsonNode kiwi = M.readTree(Files.readString(ROOT.resolve("recipes/kiwi.json")));
        JsonNode fam = M.readTree(Files.readString(ROOT.resolve("recipes/family.json")));
        check(Recipe.problems(fam).isEmpty(), "problems: " + Recipe.problems(fam));
        var k = Recipe.plugins(kiwi, new ArrayList<>()); var f = Recipe.plugins(fam, new ArrayList<>());
        for (String id : List.of("family", "tool-lists", "tool-vision", "vault", "telegram", "assistant", "steward"))
            check(f.containsKey(id), "family has " + id);
        for (String id : List.of("coder", "creator", "crypto-quote-tool", "mcp", "rss-news-tool", "tool-compute", "discord"))
            check(!f.containsKey(id), "curated out: " + id);
        check(!k.containsKey("family") && k.containsKey("tool-lists") && k.containsKey("tool-vision"), "kiwi: lists and photos, no family");
        for (String id : List.of("discord", "google-calendar")) check(!k.containsKey(id), "optional, installed on request: " + id);
        pinnedAlike(k, f);
    }

    /** kiwi-base: the kiwi's front door and researcher, ready to grow, none of the rest of the team. */
    static void kiwiBaseRecipe() throws Exception {
        JsonNode kiwi = M.readTree(Files.readString(ROOT.resolve("recipes/kiwi.json")));
        JsonNode base = M.readTree(Files.readString(ROOT.resolve("recipes/kiwi-base.json")));
        check(Recipe.problems(base).isEmpty(), "problems: " + Recipe.problems(base));
        var k = Recipe.plugins(kiwi, new ArrayList<>()); var b = Recipe.plugins(base, new ArrayList<>());
        for (String id : List.of("assistant", "researcher", "tool-search", "tool-browser", "plugin-installer", "mk8-registry", "vault", "budget", "telegram"))
            check(b.containsKey(id), "kiwi-base has " + id);
        for (String id : List.of("writer", "planner", "coder", "creator", "steward", "troubleshooter", "gmail", "google-calendar", "discord", "mcp"))
            check(!b.containsKey(id), "kiwi-base leaves out " + id);
        check(k.keySet().containsAll(b.keySet()), "every kiwi-base plugin is a kiwi plugin");
        pinnedAlike(k, b);
    }

    /** A plugin in two recipes is pinned alike (the tests build one application from their union). */
    static void pinnedAlike(Map<String, String> a, Map<String, String> b) {
        for (var e : b.entrySet()) if (a.containsKey(e.getKey()))
            check(a.get(e.getKey()).equals(e.getValue()), "one version of " + e.getKey() + " in both: " + a.get(e.getKey()) + " " + e.getValue());
    }

    /** What mk8.tools takes with a recipe (README.md: UTF-8, not empty, at most 128 KB), and a manual that covers its plugins. */
    static void manuals() throws Exception {
        for (String name : List.of("kiwi", "family", "kiwi-base")) {
            Path md = ROOT.resolve("recipes/" + name + ".md");
            check(Files.isRegularFile(md), name + ": recipes/" + name + ".md");
            byte[] bytes = Files.readAllBytes(md);
            check(bytes.length > 0 && bytes.length <= 128 * 1024, name + ": size " + bytes.length);
            String text = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            check(text.startsWith("# "), name + ": starts with its title");
            JsonNode r = M.readTree(Files.readString(ROOT.resolve("recipes/" + name + ".json")));
            for (String id : Recipe.plugins(r, new ArrayList<>()).keySet())
                check(text.contains("`" + id + "`"), name + ": the manual names " + id);
            check(text.contains("jbang mk8 new " + name), name + ": how to build it");
        }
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
