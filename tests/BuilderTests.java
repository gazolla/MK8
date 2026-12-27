///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../agent/Agent.java
//SOURCES ../launcher/Onboard.java
//SOURCES ../launcher/BuilderModel.java
//SOURCES ../launcher/Overrides.java
//SOURCES ../launcher/New.java
//SOURCES ../launcher/PluginSwap.java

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
        System.setProperty("mk8.socket", Files.createTempDirectory("mk8b").resolve("k.sock").toString());      // its own: a Kiwi may be running
        test("plugins: every one with its type; staging ignored; a broken plugin.json is reported", BuilderTests::plugins);
        test("connections: an agent's tools by its tags, internal ones left out, and what a plugin requires", BuilderTests::connections);
        test("keys: what is missing, on the plugin that needs it; no value is kept", BuilderTests::keys);
        test("save: only that line changes, a new one is added, taking it out keeps the rest; the key is no longer missing", BuilderTests::save);
        test("save: refused — empty, a line break, a personal key, one set in the system", BuilderTests::saveRefused);
        test("an LLM key against a provider: accepted, refused, unreachable", BuilderTests::llmKey);
        test("model: only what changed is written and recorded; the author's own value again is no change", BuilderTests::model);
        test("model: refused — no name, a space in it, a limit that is no number", BuilderTests::modelRefused);
        test("model: an update takes the choice; reapplied over the new version, then the new original restored", BuilderTests::modelUpdate);
        test("files: the prompt's first, README left out; saved with its line breaks, compared, restored alone", BuilderTests::files);
        test("files: an update that leaves the file as it was, one that changes it, and one that takes it away", BuilderTests::filesUpdate);
        test("prompt: persona first, the other files, the shared ones; an agent without files", BuilderTests::prompt);
        test("options: the plugin's own, by their type; the common fields left out", BuilderTests::options);
        test("options: saved with their types, only what changed; restored to the author's", BuilderTests::optionsSaved);
        test("options: refused — another type than the author's; nothing is saved, not even the good ones", BuilderTests::optionsRefused);
        test("options: an update takes the choice; reapplied, unless the author changed its type", BuilderTests::optionsUpdate);
        test("offers: the catalog and what is installed, by words; which have an update", BuilderTests::offers);
        test("install: with what it requires, in the folder of its type, app.json; the rest as it was", BuilderTests::install);
        test("update: the new files, the owner's choice kept to be reapplied; removed, its data and choices stay", BuilderTests::updateAndRemove);
        test("swap: refused — running, core, required by another, another account for a key, no newer version", BuilderTests::swapRefused);
        test("swap: a bad checksum, code that does not compile, a file in the way — nothing changes", BuilderTests::swapFails);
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

    static BuilderModel.Variable variable(BuilderModel m, String key) {
        return m.variables.stream().filter(v -> v.key().equals(key)).findFirst().orElseThrow();
    }

    static void save() throws Exception {
        Path app = app(), env = app.resolve(".env");
        Files.writeString(env, "# mine\nOTHER=\"a b\"\nT_BUILDER_LLM=old\nLAST=1\n");
        BuilderModel m = BuilderModel.load(app);
        same("http://localhost", variable(m, "T_BUILDER_LLM").llmUrl());
        check(variable(m, "T_BUILDER_SECRET").secret() && !variable(m, "T_BUILDER_ZONE").secret(), "which are secrets");
        m.save(variable(m, "T_BUILDER_LLM"), " new-key ");
        m.save(variable(m, "T_BUILDER_ZONE"), "C:\\data #1".replace("\\", "/"));
        same(List.of("# mine", "OTHER=\"a b\"", "T_BUILDER_LLM=new-key", "LAST=1", "T_BUILDER_ZONE=\"C:/data #1\""), Files.readAllLines(env));
        m = BuilderModel.load(app);
        same("C:/data #1", m.value(variable(m, "T_BUILDER_ZONE")));
        same(List.of(), m.box("clock").missing());
        m.save(variable(m, "T_BUILDER_ZONE"), null);
        same(List.of("# mine", "OTHER=\"a b\"", "T_BUILDER_LLM=new-key", "LAST=1"), Files.readAllLines(env));
        same(List.of("T_BUILDER_ZONE"), BuilderModel.load(app).box("clock").missing());
        Files.delete(env);
        m.save(variable(m, "T_BUILDER_PORT"), "C:\\my data\\\"x\"");                  // no .env yet
        same("C:\\my data\\\"x\"", m.value(variable(m, "T_BUILDER_PORT")));
        delete(app);
    }

    static void saveRefused() throws Exception {
        Path app = app(), env = app.resolve(".env");
        plugin(app, "tools", "mail", "tool", ",\"secrets\":[{\"key\":\"T_BUILDER_MAIL\",\"account\":[\"pessoal\"]}],\"envFrom\":[\"PATH\"]");
        Files.writeString(env, "KEEP=1\n");
        BuilderModel m = BuilderModel.load(app);
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put(" ", "empty");
        bad.put("a\nKEEP=2", "characters");
        for (var e : bad.entrySet()) refused(e.getValue(), m, "T_BUILDER_ZONE", e.getKey());
        refused("fixed", m, "T_BUILDER_MAIL", "x");
        refused("fixed", m, "PATH", "x");
        refused("fixed", m, "PATH", null);
        same("KEEP=1\n", Files.readString(env));
        delete(app);
    }

    static void refused(String code, BuilderModel m, String key, String value) throws Exception {
        try { m.save(variable(m, key), value); }
        catch (BuilderModel.Refused e) { same(code, e.code); return; }
        throw new AssertionError(key + " = " + value + " was saved");
    }

    static void llmKey() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", x -> {
            x.sendResponseHeaders("Bearer good".equals(x.getRequestHeaders().getFirst("Authorization")) ? 200 : 401, -1);
            x.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        same(200, Onboard.probeLlmKey(url, "good"));
        same(401, Onboard.probeLlmKey(url, "bad"));
        server.stop(0);
        try { Onboard.probeLlmKey(url, "good"); } catch (Exception expected) { return; }
        throw new AssertionError("a provider that is down answered");
    }

    static final String LLM = "\"provider\":\"openrouter\",\"temperature\":0.3,\"model\":\"%s\",\"fallbacks\":[{\"model\":\"r1\",\"provider\":\"groq\"},{\"model\":\"r2\"}]";
    static void writer(Path app, String model) throws Exception {
        plugin(app, "agents", "writer", "agent", ",\"llm\":{" + LLM.formatted(model) + "},\"agent\":{\"skillsDir\":\".\"},\"note\":\"ação\"");
    }
    static List<String> names(BuilderModel.Box b) { return b.changes().stream().map(Overrides.Change::field).toList(); }
    static BuilderModel.Box writer(BuilderModel m) { return m.box("writer"); }
    static com.fasterxml.jackson.databind.JsonNode llm(BuilderModel m) { return writer(m).plugin().manifest().path("llm"); }

    static void model() throws Exception {
        Path app = app();
        try {
            writer(app, "a");
            var before = KernelEvent.MAPPER.readTree(app.resolve("agents/writer/plugin.json").toFile());
            BuilderModel m = BuilderModel.load(app);
            m.saveModel(writer(m), "a", "r1, r2", "4096");
            check(!Files.exists(app.resolve("config")), "nothing changed, nothing recorded");
            m.saveModel(writer(m), " b ", "r3, r1", "900");
            m = BuilderModel.load(app);
            same("b", llm(m).path("model").asText());
            same("https://openrouter.ai/api/v1", BuilderModel.provider(writer(m)));
            same("[{\"model\":\"r3\"},{\"model\":\"r1\",\"provider\":\"groq\"}]", llm(m).path("fallbacks").toString());
            same(900, BuilderModel.config(writer(m)).plugin().llmMaxTokens());
            same("ação", writer(m).plugin().manifest().path("note").asText());
            same(List.of("/llm/model", "/llm/fallbacks", "/llm/maxTokens"), writer(m).changes().stream().map(Overrides.Change::field).toList());
            check(!writer(m).lost() && Overrides.lost(app).isEmpty(), "in place");
            m.saveModel(writer(m), "c", "", "900");
            m = BuilderModel.load(app);
            same("a", writer(m).changes().get(0).original().asText());
            same(List.of(), BuilderModel.fallbacks(writer(m)));
            m.saveModel(writer(m), "a", "", "900");
            m = BuilderModel.load(app);
            same(2, writer(m).changes().size());
            m.restore(writer(m), names(writer(m)));
            same(before, KernelEvent.MAPPER.readTree(app.resolve("agents/writer/plugin.json").toFile()));
            check(!Files.exists(app.resolve("config/writer.json")), "no record left");
            try (var left = Files.list(app.resolve("agents/writer"))) { same(1L, left.count()); }
        } finally { delete(app); }
    }

    static void modelRefused() throws Exception {
        Path app = app();
        try {
            writer(app, "a");
            BuilderModel m = BuilderModel.load(app);
            for (String[] c : new String[][] {{"", "", "10", "model"}, {"a b", "", "10", "model"}, {"a", "x y", "10", "model"},
                    {"a", "", "0", "tokens"}, {"a", "", "many", "tokens"}, {"a", "", "99999999999", "tokens"}})
                try { m.saveModel(writer(m), c[0], c[1], c[2]); check(false, "accepted: " + List.of(c)); }
                catch (BuilderModel.Refused e) { same(c[3], e.code); }
            check(!Files.exists(app.resolve("config")), "nothing written");
        } finally { delete(app); }
    }

    static void modelUpdate() throws Exception {
        Path app = app();
        try {
            writer(app, "a");
            BuilderModel m = BuilderModel.load(app);
            m.saveModel(writer(m), "mine", "r1,r2", "4096");
            writer(app, "a2");                                             // the update: the author's new folder
            same(Map.of("writer", List.of("llm.model")), Overrides.lost(app));
            m = BuilderModel.load(app);
            check(writer(m).lost(), "lost");
            m.saveModel(writer(m), "a2", "r1,r2", "777");                  // another field: the lost one is still to be decided
            same(Map.of("writer", List.of("llm.model")), Overrides.lost(app));
            m = BuilderModel.load(app);
            m.reapply(writer(m), names(writer(m)));
            m = BuilderModel.load(app);
            same("mine", llm(m).path("model").asText());
            same("a2", writer(m).changes().get(0).original().asText());
            check(Overrides.lost(app).isEmpty(), "back in place");
            writer(app, "a3");                                             // updated while the window shows a2
            m.restore(writer(m), names(writer(m)));                                          // the owner keeps the author's
            m = BuilderModel.load(app);
            same("a3", llm(m).path("model").asText());
            check(!llm(m).has("maxTokens") && writer(m).changes().isEmpty(), "nothing of the owner's left");
        } finally { delete(app); }
    }

    static void files() throws Exception {
        Path app = app(), dir = app.resolve("agents/writer");
        try {
            writer(app, "a");
            Files.writeString(dir.resolve("persona.md"), "# Eu\r\num\r\ndois\r\n");
            Files.writeString(dir.resolve("a-guide.md"), "guide\n");
            Files.writeString(dir.resolve("README.md"), "for people");
            Files.writeString(Files.createDirectories(dir.resolve("Refs")).resolve("a.md"), "ref");
            BuilderModel m = BuilderModel.load(app);
            same(List.of("persona.md", "a-guide.md", "Refs/a.md"), BuilderModel.files(writer(m)));
            same("# Eu\num\ndois\n", BuilderModel.text(writer(m), "persona.md"));
            m.saveFile(writer(m), "persona.md", "# Eu\num\ndois\n");
            check(!Files.exists(app.resolve("config")), "the same text is no change");
            try { m.saveFile(writer(m), "persona.md", " \n"); check(false, "blank accepted"); }
            catch (BuilderModel.Refused e) { same("blank", e.code); }
            m.saveFile(writer(m), "persona.md", "# Eu\nação\ndois\n");
            m.saveFile(writer(m), "Refs/a.md", "mine");
            m.saveModel(writer(m), "b", "r1,r2", "4096");
            same("# Eu\r\nação\r\ndois\r\n", Files.readString(dir.resolve("persona.md")));
            m = BuilderModel.load(app);
            check(BuilderModel.prompt(writer(m)).contains("ação"), "in the agent's prompt");
            same(1, writer(m).fields().size());
            same(List.of(" # Eu", "-um", "+ação", " dois", " "),
                    BuilderModel.compare(writer(m).file("persona.md").original().asText(), BuilderModel.text(writer(m), "persona.md")));
            same(List.of("…", " 3", " 4", "+x", " 5", " 6", "…"), BuilderModel.compare("1\n2\n3\n4\n5\n6\n7\n8", "1\n2\n3\n4\nx\n5\n6\n7\n8"));
            m.restore(writer(m), List.of("persona.md"));
            m = BuilderModel.load(app);
            same("# Eu\r\num\r\ndois\r\n", Files.readString(dir.resolve("persona.md")));
            same(List.of("/llm/model", "Refs/a.md"), names(writer(m)));
            same("b", llm(m).path("model").asText());
        } finally { delete(app); }
    }

    static void filesUpdate() throws Exception {
        Path app = app(), persona = app.resolve("agents/writer/persona.md");
        try {
            writer(app, "a");
            Files.writeString(persona, "one");
            BuilderModel m = BuilderModel.load(app);
            m.saveFile(writer(m), "persona.md", "mine");
            Files.writeString(persona, "one");                             // updated, this file the same
            same(Map.of("writer", List.of("persona.md")), Overrides.lost(app));
            m = BuilderModel.load(app);
            m.reapply(writer(m), List.of("persona.md"));
            same("mine", Files.readString(persona));
            Files.writeString(persona, "two");                             // the author changed it too
            m = BuilderModel.load(app);
            var c = writer(m).file("persona.md");
            same(List.of("one", "mine", "two"), List.of(c.original().asText(), c.chosen().asText(), c.now().asText()));
            m.saveFile(writer(m), "persona.md", "two and mine");           // the owner joins both
            m = BuilderModel.load(app);
            check(!writer(m).lost(), "decided");
            same("two", writer(m).file("persona.md").original().asText());
            Files.delete(persona);
            m = BuilderModel.load(app);
            check(writer(m).lost(), "the author no longer has it");
            same(List.of("persona.md"), BuilderModel.files(writer(m)));
            same("", BuilderModel.text(writer(m), "persona.md"));
            m.reapply(writer(m), List.of("persona.md"));
            m = BuilderModel.load(app);
            same("two and mine", Files.readString(persona));
            m.restore(writer(m), List.of("persona.md"));
            check(!Files.exists(persona) && !Files.exists(app.resolve("config/writer.json")), "gone, as the author left it");
        } finally { delete(app); }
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
        try {
            plugin(app, "system", "guard", "system", ",\"accessPolicy\":true,\"top\":1");
            Files.writeString(app.resolve("system/clock/README.md"), "# Clock\r\nações");
            BuilderModel m = BuilderModel.load(app);
            same("{/clock/every=900, /clock/on=true, /clock/days=[1,2]}", BuilderModel.options(m.box("clock")).toString());
            same(List.of("integer", "boolean", "list"), BuilderModel.options(m.box("clock")).keySet().stream().map(f -> BuilderModel.kind(m.box("clock"), f)).toList());
            same(Map.of(), BuilderModel.options(m.box("files")));
            same(Set.of("/top"), BuilderModel.options(m.box("guard")).keySet());      // accessPolicy says what the plugin is, it is no option
            same("# Clock\nações", BuilderModel.readme(m.box("clock")));
            same("", BuilderModel.readme(m.box("files")));
        } finally { delete(app); }
    }

    static final String TIMER = ",\"timer\":{\"every\":900,\"on\":true,\"rate\":0.5,\"text\":\"a\\nb\",\"names\":[\"x\"],\"empty\":[],\"free\":{},\"in\":{\"a/b.c\":%s}},\"top\":7";
    static void timer(Path app, String inner) throws Exception { plugin(app, "system", "timer", "system", TIMER.formatted(inner)); }
    static com.fasterxml.jackson.databind.JsonNode timer(Path app) throws Exception { return KernelEvent.MAPPER.readTree(app.resolve("system/timer/plugin.json").toFile()); }

    static void optionsSaved() throws Exception {
        Path app = app();
        try {
            timer(app, "1");
            var before = timer(app);
            BuilderModel m = BuilderModel.load(app);
            Map<String, String> typed = new LinkedHashMap<>();
            BuilderModel.options(m.box("timer")).forEach((f, v) -> typed.put(f, BuilderModel.typed(v)));
            m.saveOptions(m.box("timer"), typed);
            check(!Files.exists(app.resolve("config")), "what is shown, saved as it is, changes nothing");
            m.saveOptions(m.box("timer"), Map.of("/timer/every", " 30 ", "/timer/on", "false", "/timer/rate", "2", "/timer/text", "", "/timer/names",
                    "[ \"ação\",\n \"y\" ]", "/timer/empty", "[1]", "/timer/in/a~1b.c", "2", "/top", "-8"));
            same("{\"every\":30,\"on\":false,\"rate\":2,\"text\":\"\",\"names\":[\"ação\",\"y\"],\"empty\":[1],\"free\":{},\"in\":{\"a/b.c\":2}}", timer(app).path("timer").toString());
            same(-8, timer(app).path("top").asInt());
            m = BuilderModel.load(app);
            same(8, m.box("timer").fields().size());
            m.saveOptions(m.box("timer"), Map.of("/timer/rate", "0.25", "/timer/names", "[]"));     // the type is the author's, not the last choice's
            m = BuilderModel.load(app);
            m.saveOptions(m.box("timer"), Map.of("/timer/names", "[\"z\"]", "/timer/every", "900"));
            m = BuilderModel.load(app);
            same(7, m.box("timer").fields().size());                       // every: the author's own value again
            m.restore(m.box("timer"), names(m.box("timer")));
            same(before, timer(app));
            check(!Files.exists(app.resolve("config/timer.json")), "no record left");
        } finally { delete(app); }
    }

    static void optionsRefused() throws Exception {
        Path app = app();
        try {
            timer(app, "1");
            BuilderModel m = BuilderModel.load(app);
            String before = Files.readString(app.resolve("system/timer/plugin.json"));
            for (String[] c : new String[][] {{"every", "", "integer"}, {"every", "abc", "integer"}, {"every", "1.5", "integer"}, {"every", "5 6", "integer"},
                    {"every", "\"5\"", "integer"}, {"every", "15m", "integer"}, {"rate", "x", "number"}, {"on", "yes", "boolean"}, {"names", "x, y", "list"},
                    {"names", "[\"x\"", "list"}, {"names", "[1]", "list"}, {"names", "[\"x\", 1]", "list"}, {"names", "{}", "list"}})
                try {
                    Map<String, String> typed = new LinkedHashMap<>(Map.of("/top", "8"));
                    typed.put("/timer/" + c[0], c[1]);
                    m.saveOptions(m.box("timer"), typed);
                    check(false, "accepted: " + List.of(c));
                } catch (BuilderModel.Refused e) { same(c[2], e.code); same("/timer/" + c[0], e.field); }
            same(before, Files.readString(app.resolve("system/timer/plugin.json")));
            check(!Files.exists(app.resolve("config")), "nothing written");
        } finally { delete(app); }
    }

    static void optionsUpdate() throws Exception {
        Path app = app();
        try {
            timer(app, "1");
            BuilderModel m = BuilderModel.load(app);
            m.saveOptions(m.box("timer"), Map.of("/timer/in/a~1b.c", "5", "/timer/every", "30"));
            timer(app, "2");                                               // the update: the author's new folder
            m = BuilderModel.load(app);
            check(m.box("timer").lost(), "lost");
            m.reapply(m.box("timer"), names(m.box("timer")));
            same(List.of(5, 30), List.of(timer(app).at("/timer/in/a~1b.c").asInt(), timer(app).at("/timer/every").asInt()));
            timer(app, "\"2m\"");                                          // now a text
            m = BuilderModel.load(app);
            same("text", BuilderModel.kind(m.box("timer"), "/timer/in/a~1b.c"));
            try { m.reapply(m.box("timer"), names(m.box("timer"))); check(false, "a number over a text"); }
            catch (BuilderModel.Refused e) { same("retyped", e.code); same("/timer/in/a~1b.c", e.field); }
            same(900, timer(app).at("/timer/every").asInt());
            m.restore(m.box("timer"), List.of("/timer/in/a~1b.c"));           // the author's for this one, and the other goes back
            m = BuilderModel.load(app);
            m.reapply(m.box("timer"), names(m.box("timer")));
            same("2m30", timer(app).at("/timer/in/a~1b.c").asText() + timer(app).at("/timer/every").asText());
        } finally { delete(app); }
    }

    // ── Plugins from a local registry ────────────────────────────────────────

    static byte[] zip(String... files) throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        try (var z = new java.util.zip.ZipOutputStream(out)) {
            for (int i = 0; i < files.length; i += 2) {
                z.putNextEntry(new java.util.zip.ZipEntry(files[i]));
                z.write(files[i + 1].getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return out.toByteArray();
    }

    /** x-tool 2.0.0 (requires x-base, which is there too), and what each test changes in it. */
    static com.sun.net.httpserver.HttpServer registry(String more, String code, boolean lies) throws Exception {
        Map<String, byte[]> zips = new HashMap<>();
        for (String[] p : new String[][] {{"x-tool", ",\"requires\":{\"plugins\":[\"x-base\"]},\"timer\":{\"every\":60}" + more}, {"x-base", ""}})
            zips.put(p[0], zip("plugin.json", "{\"id\":\"" + p[0] + "\",\"type\":\"tool\",\"version\":\"2.0.0\",\"description\":\"new\",\"launch\":{\"command\":[\"jbang\",\"X.java\"]},"
                    + "\"capabilities\":[{\"name\":\"" + p[0] + ".do\"}]" + p[1] + "}", "X.java", code));
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/plugins/", x -> {
            String[] path = x.getRequestURI().getPath().split("/");
            byte[] zip = zips.get(path[3]), body;
            try {
                if (zip == null) body = null;
                else if (path[path.length - 1].equals("download")) body = zip;
                else {
                    String sha = RegistryClient.sha256(lies ? new byte[1] : zip);
                    var manifest = KernelEvent.MAPPER.readTree(path[3].equals("x-tool") ? "{\"requires\":{\"plugins\":[\"x-base\"]}}" : "{}");
                    body = ("{\"id\":\"" + path[3] + "\",\"latestVersion\":\"2.0.0\",\"author\":{\"username\":\"ana\"},\"version\":{\"version\":\"2.0.0\",\"sha256\":\"" + sha + "\",\"manifest\":" + manifest + "}}").getBytes();
                }
            } catch (Exception e) { throw new java.io.IOException(e); }
            x.sendResponseHeaders(body == null ? 404 : 200, body == null ? -1 : body.length);
            if (body != null) x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        RegistryClient.base = "http://127.0.0.1:" + server.getAddress().getPort();
        RegistryClient.cacheOverride = Files.createTempDirectory("mk8-builder-cache");
        return server;
    }

    static final Path ROOT = Path.of(System.getProperty("user.dir"));
    static List<String> swap(Path app, String id) throws Exception { return PluginSwap.install(ROOT, app, id, () -> { }, false); }

    /** Every file of the application with its text. */
    static Map<String, String> snapshot(Path app) throws Exception {
        Map<String, String> out = new TreeMap<>();
        try (var s = Files.walk(app)) { for (Path f : s.filter(Files::isRegularFile).toList()) out.put(app.relativize(f).toString(), Files.readString(f)); }
        try (var s = Files.walk(app)) { s.filter(f -> f.getFileName().toString().startsWith("_") && !f.endsWith("_staging")).forEach(f -> out.put("left: " + f, "")); }
        return out;
    }

    static void swapRefusal(String code, String field, Path app, Body body) throws Exception {
        var before = snapshot(app);
        try { body.run(); }
        catch (BuilderModel.Refused e) { same(code, e.code); check(field == null || e.field.contains(field), "says which: " + e.field); same(before, snapshot(app)); return; }
        throw new AssertionError(code + " was accepted");
    }

    static void offers() throws Exception {
        Path app = app();
        try {
            BuilderModel m = BuilderModel.load(app);
            var catalog = KernelEvent.MAPPER.readTree("[{\"id\":\"clock\",\"type\":\"system\",\"latestVersion\":\"1.10.0\",\"capabilities\":[]},{\"id\":\"files\",\"type\":\"tool\",\"latestVersion\":\"1.0.0\"},"
                    + "{\"id\":\"x-mail\",\"type\":\"tool\",\"latestVersion\":\"1.0.0\",\"description\":\"Sends letters\",\"author\":{\"username\":\"ana\"},\"tags\":[\"post\"],\"capabilities\":[\"mail.send\"]}]");
            same(List.of("boss", "clerk", "clock", "files", "secretive", "x-mail"), m.offers(catalog, "").stream().map(BuilderModel.Offer::id).toList());
            same(List.of("clock"), m.offers(catalog, " ").stream().filter(BuilderModel.Offer::newer).map(BuilderModel.Offer::id).toList());
            for (String words : List.of("LETTERS", "mail.send post", "ana tool")) same(List.of("x-mail"), m.offers(catalog, words).stream().map(BuilderModel.Offer::id).toList());
            var mail = m.offers(catalog, "x-mail").get(0);
            check(mail.installed() == null && "1.0.0".equals(mail.latest()) && "ana".equals(mail.author()), "not installed: " + mail);
            same(null, m.offers(catalog, "boss").get(0).latest());             // made here
            same(5, m.offers(KernelEvent.MAPPER.createArrayNode(), "").size());        // no connection: what is installed
        } finally { delete(app); }
    }

    static void install() throws Exception {
        Path app = app();
        var server = registry("", "class X {}", false);
        try {
            Files.writeString(app.resolve("app.json"), "{\"name\":\"mine\",\"kernel\":{\"interceptors\":[\"I\"]},\"plugins\":{\"files\":{\"version\":\"1.0.0\"}}}");
            var before = snapshot(app);
            same(Set.of("x-tool", "x-base"), Set.copyOf(swap(app, "x-tool")));
            check(Files.isRegularFile(app.resolve("tools/x-tool/X.java")) && Files.isRegularFile(app.resolve("tools/x-base/plugin.json")), "both in tools/");
            var meta = KernelEvent.MAPPER.readTree(app.resolve("app.json").toFile());
            same("I1.0.0", meta.at("/kernel/interceptors/0").asText() + meta.at("/plugins/files/version").asText());
            same("2.0.0 ana mk8.tools", meta.at("/plugins/x-tool/version").asText() + " " + meta.at("/plugins/x-tool/author").asText() + " " + meta.at("/plugins/x-tool/origin").asText());
            check(meta.at("/plugins/x-tool/sha256").asText().length() == 64 && meta.at("/plugins/x-base/dependency").asBoolean(), "sha256, dependency");
            var after = snapshot(app);
            after.keySet().removeIf(f -> f.contains("x-tool") || f.contains("x-base"));
            before.put("app.json", after.get("app.json"));
            same(before, after);
        } finally { server.stop(0); delete(app); }
    }

    static void updateAndRemove() throws Exception {
        Path app = app();
        var server = registry("", "class X {}", false);
        try {
            plugin(app, "tools", "x-base", "tool", "");
            plugin(app, "tools", "x-tool", "tool", ",\"timer\":{\"every\":900}");
            Files.writeString(app.resolve("tools/x-tool/Old.java"), "class Old {}");
            Files.writeString(Files.createDirectories(app.resolve("data")).resolve("x-tool.json"), "{}");
            BuilderModel m = BuilderModel.load(app);
            m.saveOptions(m.box("x-tool"), Map.of("/timer/every", "5"));
            same(List.of("x-tool"), swap(app, "x-tool"));                      // x-base is there: it stays as it is
            check(!Files.exists(app.resolve("tools/x-tool/Old.java")), "the author's folder, whole");
            m = BuilderModel.load(app);
            same("2.0.0", m.box("x-tool").plugin().version());
            check(m.box("x-tool").lost(), "to be reapplied");
            m.reapply(m.box("x-tool"), names(m.box("x-tool")));
            same(5, BuilderModel.load(app).box("x-tool").plugin().manifest().at("/timer/every").asInt());
            PluginSwap.remove(app, "x-tool");
            same(null, BuilderModel.load(app).box("x-tool"));
            check(!Files.exists(app.resolve("tools/x-tool")) && Files.exists(app.resolve("data/x-tool.json")) && Files.exists(app.resolve("config/x-tool.json")), "only the plugin");
            check(!KernelEvent.MAPPER.readTree(app.resolve("app.json").toFile()).at("/plugins").has("x-tool"), "out of app.json");
            check(snapshot(app).keySet().stream().noneMatch(f -> f.startsWith("left")), "nothing left aside");
        } finally { server.stop(0); delete(app); }
    }

    static void swapRefused() throws Exception {
        Path app = app();
        var server = registry(",\"secrets\":[{\"key\":\"T_X\",\"account\":[\"pessoal\"]}]", "class X {}", false);
        try {
            plugin(app, "system", "heart", "system", ",\"core\":true");
            swapRefusal("core", "heart", app, () -> PluginSwap.remove(app, "heart"));
            swapRefusal("needed", "clerk → clock", app, () -> PluginSwap.remove(app, "clock"));
            swapRefusal("needed", "clock → files.read", app, () -> PluginSwap.remove(app, "files"));
            plugin(app, "tools", "other", "tool", ",\"secrets\":[{\"key\":\"T_X\"}]");
            swapRefusal("account", "T_X", app, () -> swap(app, "x-tool"));
            delete(app.resolve("tools/other"));
            plugin(app, "tools", "x-tool", "tool", ",\"capabilities\":[{\"name\":\"old.do\"}]");
            plugin(app, "tools", "user", "tool", ",\"requires\":{\"capabilities\":[\"old.do\"]}");
            swapRefusal("needed", "user → old.do", app, () -> swap(app, "x-tool"));         // the new version no longer offers it
            delete(app.resolve("tools/user"));
            swap(app, "x-tool");
            swapRefusal("latest", "x-tool", app, () -> swap(app, "x-tool"));
            Path socket = Path.of(KernelSocket.PATH);
            try (var kernel = java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {
                kernel.bind(java.net.UnixDomainSocketAddress.of(socket));
                swapRefusal("running", null, app, () -> PluginSwap.remove(app, "x-tool"));
                swapRefusal("running", null, app, () -> swap(app, "x-base"));
            } finally { Files.deleteIfExists(socket); }
        } finally { server.stop(0); delete(app); }
    }

    static void swapFails() throws Exception {
        Path app = ROOT.resolve("projects/zz-builder-swap");                       // under projects/: its copy is compiled there
        if (Files.exists(app)) delete(app);
        plugin(app, "tools", "x-tool", "tool", "");
        plugin(app, "tools", "x-base", "tool", "");
        Files.writeString(app.resolve(".env"), "KEY=never-copied");
        try {
            for (boolean lies : new boolean[] {true, false}) {
                var server = registry("", "class X { this does not compile }", lies);
                try {
                    var before = snapshot(app);
                    try { PluginSwap.install(ROOT, app, "x-tool", () -> { }, true); check(false, "installed"); }
                    catch (New.Problem e) { check(e.getMessage().contains(lies ? "checksum" : "does not compile"), e.getMessage()); }
                    same(before, snapshot(app));
                    check(!Files.exists(ROOT.resolve("projects/_new-zz-builder-swap")), "no copy left");
                } finally { server.stop(0); }
            }
            var server = registry("", "class X {}", false);
            try {
                Files.createDirectories(app.resolve("app.json/full"));             // app.json cannot be written: the last step fails
                var before = snapshot(app);
                try { swap(app, "x-tool"); check(false, "installed"); } catch (java.io.IOException expected) { }
                same(before, snapshot(app));
                delete(app.resolve("app.json"));
                delete(app.resolve("tools/x-base"));
                Files.createDirectories(app.resolve("tools/x-base"));               // a folder that is no plugin
                try { swap(app, "x-tool"); check(false, "installed"); } catch (New.Problem e) { check(e.getMessage().contains("x-base"), e.getMessage()); }
            } finally { server.stop(0); }
        } finally { delete(app); }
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
