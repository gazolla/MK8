///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/system/plugin-installer/PluginInstallerTool.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * InstallerTests — regression tests for the transactional plugin installer (Kiwi).
 *
 * Run from anywhere:   jbang tests/InstallerTests.java
 * Exit code 0 = all passed, 1 = at least one failure.
 *
 * Each test installs into a throw-away Kiwi-like tree. The smoke-gate tests build a tiny tool
 * and run it against a real, isolated kernel started from this repository.
 */
public class InstallerTests {

    static int passed = 0, failed = 0;
    static final Path MK8 = findMk8Root();

    public static void main(String[] args) {
        test("validation: invalid name rejected, nothing written",      InstallerTests::rejectsBadName);
        test("validation: javaFilePath cannot leave workspace/",         InstallerTests::rejectsTraversal);
        test("validation: existing plugin needs overwrite",              InstallerTests::needsOverwrite);
        test("promote: overwrite replaces, leaves no staging/backup",    InstallerTests::overwriteReplaces);
        test("promote: failed move restores the previous version",       InstallerTests::rollbackOnFailedMove);
        test("build: broken code keeps the installed version",           InstallerTests::brokenBuildKeepsOld);
        test("smoke gate: working tool is installed",                    InstallerTests::smokePassInstalls);
        test("smoke gate: tool answering an error is not installed",     InstallerTests::smokeFailBlocks);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Validation ────────────────────────────────────────────────────────────

    static void rejectsBadName() throws Exception {
        Path kiwi = kiwiTree();
        expectThrows(IllegalArgumentException.class, () -> install(kiwi, req("agent", "../evil", agentJson("evil"), "", "", false, null)));
        check(!Files.exists(kiwi.resolve("evil")) && emptyDir(kiwi.resolve("agents")), "nothing written");
    }

    static void rejectsTraversal() throws Exception {
        Path kiwi = kiwiTree();
        Files.writeString(kiwi.resolve("secret.java"), "///usr/bin/env jbang\npublic class Secret {}");
        expectThrows(SecurityException.class,
                () -> install(kiwi, req("tool", "sneaky", toolJson("sneaky", "Secret"), "", "../secret.java", false, null)));
        check(emptyDir(kiwi.resolve("tools")), "nothing written");
    }

    static void needsOverwrite() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, req("agent", "helper", agentJson("helper"), "", "", false, null));
        expectThrows(IllegalStateException.class, () -> install(kiwi, req("agent", "helper", agentJson("helper"), "", "", false, null)));
    }

    // ── Promotion ─────────────────────────────────────────────────────────────

    static void overwriteReplaces() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, reqPersona("helper", "v1", false));
        install(kiwi, reqPersona("helper", "v2", true));
        check(Files.readString(kiwi.resolve("agents/helper/persona.md")).equals("v2"), "new version installed");
        check(onlyChild(kiwi.resolve("agents"), "helper"), "no _staging/_backup directories left");
    }

    static void rollbackOnFailedMove() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, reqPersona("helper", "v1", false));
        Path dest = kiwi.resolve("agents/helper");
        Path missingStaging = dest.resolveSibling("_staging-does-not-exist");
        expectThrows(IllegalStateException.class,
                () -> PluginInstallerTool.promote(missingStaging, dest, "_backup-test", null));
        check(Files.readString(dest.resolve("persona.md")).equals("v1"), "previous version restored");
        check(onlyChild(kiwi.resolve("agents"), "helper"), "backup moved back");
    }

    // ── Build and smoke gate ──────────────────────────────────────────────────

    static void brokenBuildKeepsOld() throws Exception {
        Path kiwi = kiwiTree();
        Path dest = Files.createDirectories(kiwi.resolve("tools/calc"));
        Files.writeString(dest.resolve("plugin.json"), "{\"id\":\"calc\",\"old\":true}");
        String broken = "///usr/bin/env jbang \"$0\" \"$@\" ; exit $?\npublic class Calc { void x( }\n";
        var e = expectThrows(RuntimeException.class,
                () -> install(kiwi, req("tool", "calc", toolJson("calc", "Calc"), broken, "", true, null)));
        check(e.getMessage().contains("jbang build failed"), "build failure reported: " + e.getMessage());
        check(Files.readString(dest.resolve("plugin.json")).contains("\"old\":true"), "installed version untouched");
        check(onlyChild(kiwi.resolve("tools"), "calc"), "staging removed");
    }

    static void smokePassInstalls() throws Exception {
        Path kiwi = kiwiTree();
        JsonNode smoke = KernelEvent.MAPPER.readTree("{\"capability\":\"tool.echo\",\"input\":{\"text\":\"hi\"}}");
        String result = install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false), "", false, smoke));
        check(result.contains("smoke gate: passed"), "smoke gate passed: " + result);
        check(Files.exists(kiwi.resolve("tools/echo-tool/EchoTool.java")), "tool installed");
        check(onlyChild(kiwi.resolve("tools"), "echo-tool"), "no staging left");
    }

    static void smokeFailBlocks() throws Exception {
        Path kiwi = kiwiTree();
        JsonNode smoke = KernelEvent.MAPPER.readTree("{\"capability\":\"tool.echo\",\"input\":{\"text\":\"hi\"}}");
        var e = expectThrows(IllegalStateException.class,
                () -> install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(true), "", false, smoke)));
        check(e.getMessage().contains("smoke gate failed"), "smoke failure reported: " + e.getMessage());
        check(emptyDir(kiwi.resolve("tools")), "tool not installed, staging removed");
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    /** A throw-away Kiwi-like project: <tmp>/kiwi/{tools,agents,system,workspace}. */
    static Path kiwiTree() throws Exception {
        Path kiwi = Files.createTempDirectory("mk8inst").resolve("kiwi");
        for (String d : List.of("tools", "agents", "system", "workspace")) Files.createDirectories(kiwi.resolve(d));
        return kiwi;
    }

    static String install(Path kiwi, PluginInstallerTool.Request r) throws Exception {
        return PluginInstallerTool.install(kiwi, MK8, r, null);
    }

    static PluginInstallerTool.Request req(String type, String name, String pluginJson, String javaCode,
                                           String javaFilePath, boolean overwrite, JsonNode smokeTest) {
        return new PluginInstallerTool.Request(type, name, pluginJson, javaCode, javaFilePath, "",
                overwrite, smokeTest, false, "");
    }

    static PluginInstallerTool.Request reqPersona(String name, String persona, boolean overwrite) {
        return new PluginInstallerTool.Request("agent", name, agentJson(name), "", "", persona, overwrite, null, false, "");
    }

    static String agentJson(String id) {
        return "{\"id\":\"" + id + "\",\"type\":\"agent\",\"version\":\"1.0.0\","
             + "\"launch\":{\"command\":[\"jbang\",\"../../../../agent/Agent.java\",\".\"]}}";
    }

    static String toolJson(String id, String cls) {
        return "{\"id\":\"" + id + "\",\"type\":\"tool\",\"version\":\"1.0.0\",\"lifecycle\":{\"mode\":\"on-demand\"},"
             + "\"launch\":{\"command\":[\"jbang\",\"" + cls + ".java\"]},"
             + "\"subscribes\":[\"capability.tool.echo\"],"
             + "\"capabilities\":[{\"name\":\"tool.echo\",\"triggerEvent\":\"capability.tool.echo\"}]}";
    }

    /** A minimal tool built on the real SDK (absolute //SOURCES, so it compiles from a temp tree). */
    static String echoTool(boolean answerError) {
        String k = MK8.resolve("kernel").toString().replace('\\', '/');
        return """
            ///usr/bin/env jbang "$0" "$@" ; exit $?
            //JAVA 21+
            //DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
            //DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
            //SOURCES %1$s/KernelEvent.java
            //SOURCES %1$s/interceptors/plugin/PluginConfig.java
            //SOURCES %1$s/interceptors/plugin/PluginBase.java
            import java.util.Map;
            public class EchoTool {
                public static void main(String[] a) throws Exception {
                    PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, (json, out) -> {
                        KernelEvent ev = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
                        if (!"capability.tool.echo".equals(ev.type())) return;
                        String text = KernelEvent.MAPPER.readTree(ev.payload()).path("input").path("text").asText();
                        String type = %2$s ? "capability.error" : "capability.result";
                        String body = %2$s ? "{\\"reason\\":\\"boom\\"}"
                                           : KernelEvent.MAPPER.writeValueAsString(Map.of("result", "echo:" + text));
                        PluginBase.publish(KernelEvent.withCorrelation(type, body, "echo-tool",
                                ev.correlationId(), ev.sessionId()), out);
                    });
                }
            }
            """.formatted(k, answerError);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t.getMessage()); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }

    static <T extends Throwable> T expectThrows(Class<T> type, Body body) {
        try { body.run(); }
        catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError("expected " + type.getSimpleName() + " got " + t);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    static boolean emptyDir(Path dir) throws Exception {
        try (var s = Files.list(dir)) { return s.findAny().isEmpty(); }
    }

    static boolean onlyChild(Path dir, String name) throws Exception {
        try (var s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).toList().equals(List.of(name));
        }
    }

    static Path findMk8Root() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.exists(p.resolve("kernel/Kernel.java"))) return p;
        throw new IllegalStateException("run from inside the MK8 repository");
    }
}
