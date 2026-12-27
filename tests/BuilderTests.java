///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../agent/Agent.java
//SOURCES ../launcher/Onboard.java
//SOURCES ../launcher/BuilderModel.java

import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;

/**
 * BuilderTests — MK8Builder without its window: what it reads of an application (launcher/BuilderModel.java)
 * and its texts in the two languages (launcher/i18n).
 *
 *   jbang tests/BuilderTests.java      (from the MK8 root)
 */
public class BuilderTests {

    static int passed = 0, failed = 0;
    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); System.out.println("  PASS  " + name); passed++; }
        catch (Throwable t) { System.out.println("  FAIL  " + name + " -> " + t); t.printStackTrace(System.out); failed++; }
    }
    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }
    static void same(Object want, Object got) { check(Objects.equals(want, got), "expected " + want + ", got " + got); }

    static final Path LAUNCHER = Path.of(System.getProperty("user.dir"), "launcher");

    public static void main(String[] args) throws Exception {
        test("plugins: every one with its type; staging ignored; a broken plugin.json is reported", BuilderTests::plugins);
        test("connections: an agent's tools by its tags, internal ones left out, and what a plugin requires", BuilderTests::connections);
        test("keys: what is missing, on the plugin that needs it; no value is kept", BuilderTests::keys);
        test("prompt: persona first, the other files, the shared ones; an agent without files", BuilderTests::prompt);
        test("options: the plugin's own, flattened; the common fields left out", BuilderTests::options);
        test("an empty application has no plugins and no problems", BuilderTests::empty);
        test("language: the saved one, else the system's; an unknown or unreadable choice is ignored", BuilderTests::language);
        test("texts: the same keys and parameters in both languages, none empty, every one used exists", BuilderTests::texts);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── A small application ──────────────────────────────────────────────────

    static void plugin(Path app, String folder, String id, String type, String rest) throws Exception {
        Path d = Files.createDirectories(app.resolve(folder).resolve(id));
        Files.writeString(d.resolve("plugin.json"),
                "{\"id\":\"" + id + "\",\"type\":\"" + type + "\",\"version\":\"1.0.0\",\"description\":\"about " + id + "\"" + rest + "}");
    }

    static Path app() throws Exception {
        Path app = Files.createTempDirectory("mk8-builder-");
        String llm = ",\"llm\":{\"model\":\"m\",\"baseUrl\":\"http://localhost\",\"apiKeyEnv\":\"T_BUILDER_LLM\"}";
        plugin(app, "agents", "boss", "agent", llm + ",\"agent\":{\"skillsDir\":\".\"},\"capabilities\":[{\"name\":\"agent.boss\"}]");
        plugin(app, "agents", "clerk", "agent", llm + ",\"agent\":{\"skillsDir\":\".\",\"include\":[\"shared/team.md\"],\"toolTags\":[\"files\"]}"
                + ",\"requires\":{\"plugins\":[\"clock\",\"absent\"]},\"capabilities\":[{\"name\":\"agent.clerk\"}]");
        plugin(app, "tools", "files", "tool", ",\"capabilities\":[{\"name\":\"files.read\",\"tags\":[\"files\"]}]");
        plugin(app, "tools", "secretive", "tool", ",\"capabilities\":[{\"name\":\"hidden.op\",\"tags\":[\"files\"],\"internal\":true}]");
        plugin(app, "system", "clock", "system", ",\"requires\":{\"capabilities\":[\"files.read\"]},\"envFrom\":[\"T_BUILDER_ZONE\",\"T_BUILDER_PORT\"],"
                + "\"envMeta\":{\"T_BUILDER_ZONE\":{\"prompt\":\"Time zone\",\"optional\":false},\"T_BUILDER_PORT\":{\"prompt\":\"Port\",\"optional\":true}},"
                + "\"secrets\":[{\"key\":\"T_BUILDER_SECRET\"}],\"clock\":{\"every\":900,\"on\":true,\"days\":[1,2],\"none\":{}}");
        plugin(app, "tools", "_staging", "tool", "");
        return app;
    }

    static void delete(Path dir) throws Exception {
        try (var s = Files.walk(dir)) { for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p); }
    }

    // ── Tests ────────────────────────────────────────────────────────────────

    static void plugins() throws Exception {
        Path app = app();
        Files.writeString(Files.createDirectories(app.resolve("tools/broken")).resolve("plugin.json"), "{ not json");
        BuilderModel m = BuilderModel.load(app);
        same(List.of("boss", "clerk", "clock", "files", "secretive"), m.boxes.stream().map(BuilderModel.Box::id).toList());
        same("system", m.box("clock").type());
        same(null, m.box("absent"));
        check(m.problems.size() == 1 && m.problems.get(0).contains("broken"), "the broken one: " + m.problems);
        delete(app);
    }

    static void connections() throws Exception {
        Path app = app();
        BuilderModel m = BuilderModel.load(app);
        same(Set.of("files.read"), m.tools(m.box("clerk")));
        same(Set.of("files", "clock"), m.uses(m.box("clerk")));                    // "absent" is not installed
        same(Set.of("files", "clerk"), m.uses(m.box("boss")));                     // no tags: every public one, never itself
        same(Set.of("files"), m.uses(m.box("clock")));                             // by capability
        same(Set.of(), m.uses(m.box("files")));
        same(Set.of(), m.tools(m.box("clock")));
        delete(app);
    }

    static void keys() throws Exception {
        Path app = app();
        BuilderModel m = BuilderModel.load(app);
        same(List.of("T_BUILDER_LLM"), m.box("boss").missing());
        same(List.of("T_BUILDER_ZONE"), m.box("clock").missing());                 // the optional one and the vault's are not missing
        BuilderModel.Variable secret = m.variables.stream().filter(v -> v.key().equals("T_BUILDER_SECRET")).findFirst().orElseThrow();
        check(secret.vault() && !secret.missing(), "the vault's: " + secret);

        Files.writeString(app.resolve(".env"), "T_BUILDER_LLM=value-never-shown\nT_BUILDER_ZONE=UTC-never-shown\n");
        m = BuilderModel.load(app);
        same(List.of(), m.box("boss").missing());
        same(List.of(), m.box("clock").missing());
        same(".env", m.variables.stream().filter(v -> v.key().equals("T_BUILDER_LLM")).findFirst().orElseThrow().source());
        check(!m.variables.toString().contains("never-shown") && !m.boxes.toString().contains("never-shown"), "a value was kept");
        delete(app);
    }

    static void prompt() throws Exception {
        Path app = app(), clerk = app.resolve("agents/clerk");
        Files.writeString(clerk.resolve("persona.md"), "I AM THE CLERK");
        Files.writeString(clerk.resolve("a-guide.md"), "THE GUIDE");
        Files.writeString(clerk.resolve("README.md"), "FOR PEOPLE");
        Files.writeString(Files.createDirectories(clerk.resolve("shared")).resolve("team.md"), "THE TEAM RULES");
        BuilderModel m = BuilderModel.load(app);
        String p = BuilderModel.prompt(m.box("clerk"));
        check(p.startsWith("I AM THE CLERK"), "persona first");
        check(p.contains("THE GUIDE") && p.contains("THE TEAM RULES") && !p.contains("FOR PEOPLE"), "the files of the prompt");
        check(BuilderModel.prompt(m.box("boss")).contains("`boss`"), "without files, its identity");
        delete(app);
    }

    static void options() throws Exception {
        Path app = app();
        BuilderModel m = BuilderModel.load(app);
        same(Map.of("clock.every", "900", "clock.on", "true", "clock.days", "[1,2]", "clock.none", "{}"), BuilderModel.options(m.box("clock")));
        same(Map.of(), BuilderModel.options(m.box("files")));
        delete(app);
    }

    static void empty() throws Exception {
        Path app = Files.createTempDirectory("mk8-builder-");
        BuilderModel m = BuilderModel.load(app);
        check(m.boxes.isEmpty() && m.variables.isEmpty() && m.problems.isEmpty(), "nothing in it");
        delete(app);
    }

    static void language() throws Exception {
        Locale pt = Locale.of("pt", "PT"), fr = Locale.FRANCE;
        same("pt-BR", BuilderModel.language(null, pt));
        same("en-US", BuilderModel.language(null, fr));
        same("en-US", BuilderModel.language("en-US", pt));
        same("pt-BR", BuilderModel.language("xx", pt));
        Path dir = Files.createTempDirectory("mk8-builder-"), file = dir.resolve("sub/builder.properties");
        same(null, BuilderModel.savedLanguage(file));
        BuilderModel.saveLanguage(file, "pt-BR");
        same("pt-BR", BuilderModel.savedLanguage(file));
        Files.write(file, new byte[]{(byte) 0xff, (byte) 0xfe, 0});
        same(null, BuilderModel.savedLanguage(file));
        delete(dir);
    }

    static final Pattern PARAMETER = Pattern.compile("\\{\\d}"), USED = Pattern.compile("\\bt\\(\"([^\"]+)\"");

    static void texts() throws Exception {
        Properties en = new Properties(), pt = new Properties();
        try (var in = Files.newBufferedReader(LAUNCHER.resolve("i18n/builder_en_US.properties"))) { en.load(in); }
        try (var in = Files.newBufferedReader(LAUNCHER.resolve("i18n/builder_pt_BR.properties"))) { pt.load(in); }
        same(new TreeSet<>(en.stringPropertyNames()), new TreeSet<>(pt.stringPropertyNames()));
        for (String k : en.stringPropertyNames()) {
            check(!en.getProperty(k).isBlank() && !pt.getProperty(k).isBlank(), "empty text: " + k);
            same(parameters(en.getProperty(k)), parameters(pt.getProperty(k)));
            for (Properties p : List.of(en, pt))
                check(parameters(p.getProperty(k)).isEmpty() || !p.getProperty(k).contains("'"), "an apostrophe hides the parameters: " + k);
        }
        Set<String> used = new TreeSet<>();
        Matcher m = USED.matcher(Files.readString(LAUNCHER.resolve("Builder.java")));
        while (m.find()) used.add(m.group(1));
        check(!used.isEmpty(), "no text found in Builder.java");
        same(used, new TreeSet<>(en.stringPropertyNames()));                       // none missing, none left over
    }

    static Set<String> parameters(String text) {
        return PARAMETER.matcher(text).results().map(MatchResult::group).collect(Collectors.toCollection(TreeSet::new));
    }
}
