///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/t-kiwi/system/plugin-installer/PluginInstallerTool.java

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
        test("smoke gate: expected-error case hides raw refusal text",   InstallerTests::smokeExpectedErrorHidesRawRefusal);
        test("regression: replacing a tool keeps capabilities and needs a case", InstallerTests::regressionPreconditions);
        test("regression: old cases must pass, the new case joins the suite", InstallerTests::regressionGate);
        test("proposal: gated, diff kept, nothing installed; apply installs once", InstallerTests::proposeAndApply);
        test("proposal: refused if the installed version changed",       InstallerTests::applyRefusesStale);
        test("rollback: the replaced version comes back once; listed as rolled back", InstallerTests::rollbackRestores);
        test("rollback: refused unless applied, unchanged since and previous intact", InstallerTests::rollbackRefusals);
        test("agent change: its other files (mind.md…) are kept",       InstallerTests::agentChangeKeepsFiles);
        test("agent change: no capability dropped, no wider access",     InstallerTests::agentChangeAccess);
        test("bundle: a whole plugin folder installs, its cases gate it", InstallerTests::bundleInstalls);
        test("bundle: hidden, binary, escaping or mixed input refused",  InstallerTests::bundleRefusals);
        test("bundle: propose keeps the files, apply installs them",     InstallerTests::bundleProposeApply);
        test("diff: unified hunks with context",                         InstallerTests::unifiedDiff);
        test("cacheScope: idempotent + secrets needs session or global", InstallerTests::cacheScopeRule);
        test("cacheScope: every plugin.json in the repository obeys it",  InstallerTests::cacheScopeRepo);
        test("account: one key is one account for every plugin (F5)",   InstallerTests::accountRule);
        test("account: the application's plugins agree on every key",  InstallerTests::accountRepo);
        test("remove: folder gone, data kept unless purged; core refused", InstallerTests::removePlugin);
        test("requires: newer platform, missing plugin or capability refused; secrets need a vault", InstallerTests::requiresChecked);
        test("check: an installed tool's gates run again, nothing changes", InstallerTests::checkInstalled);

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
                () -> install(kiwi, req("tool", "calc", toolJson("calc", "Calc"), broken, "", true, smoke("hi", null))));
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

    static void smokeExpectedErrorHidesRawRefusal() throws Exception {
        Path kiwi = kiwiTree();
        JsonNode smoke = KernelEvent.MAPPER.readTree(
                "{\"capability\":\"tool.echo\",\"input\":{\"text\":\"hi\"},\"error\":true,\"contains\":[\"boom\"]}");
        String result = install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(true), "", false, smoke));
        check(result.contains("smoke gate: passed") && result.contains("refused as expected in isolated check"),
                "expected refusal summary: " + result);
        check(!result.contains("boom"), "raw error payload must not leak into success summary: " + result);
    }

    // ── Regression suite and proposals (D4) ───────────────────────────────────

    static JsonNode smoke(String text, String contains) throws Exception {
        return KernelEvent.MAPPER.readTree("{\"capability\":\"tool.echo\",\"input\":{\"text\":\"" + text + "\"}"
                + (contains != null ? ",\"contains\":[\"" + contains + "\"]" : "") + "}");
    }

    static void regressionPreconditions() throws Exception {
        Path kiwi = kiwiTree();
        Path dest = Files.createDirectories(kiwi.resolve("tools/echo-tool"));
        Files.writeString(dest.resolve("plugin.json"), toolJson("echo-tool", "EchoTool"));
        String noCaps = "{\"id\":\"echo-tool\",\"type\":\"tool\",\"version\":\"2.0.0\",\"launch\":{\"command\":[\"jbang\",\"EchoTool.java\"]}}";
        var dropped = expectThrows(IllegalArgumentException.class,
                () -> install(kiwi, req("tool", "echo-tool", noCaps, echoTool(false), "", true, smoke("hi", null))));
        check(dropped.getMessage().contains("tool.echo"), "dropping a capability refused: " + dropped.getMessage());
        var noCase = expectThrows(IllegalArgumentException.class,
                () -> install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false), "", true, null)));
        check(noCase.getMessage().contains("regression case"), "no case to run refused: " + noCase.getMessage());
        Files.writeString(dest.resolve("regression.json"), "{\"cases\":[{\"capability\":\"tool.echo\",\"input\":{\"text\":\"a\"}}]}");
        var skip = expectThrows(IllegalStateException.class, () -> install(kiwi, new PluginInstallerTool.Request("tool", "echo-tool",
                toolJson("echo-tool", "EchoTool"), echoTool(false), "", "", true, null, true, "no network")));
        check(skip.getMessage().contains("cannot be skipped"), "suite cannot be skipped: " + skip.getMessage());
        check(Files.readString(dest.resolve("plugin.json")).contains("tool.echo") && onlyChild(kiwi.resolve("tools"), "echo-tool"), "untouched");
    }

    static void regressionGate() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false), "", false, smoke("hi", "echo:hi")));
        Path suite = kiwi.resolve("tools/echo-tool/regression.json");
        check(Files.readString(suite).contains("echo:hi"), "the passing smoke test became a case");
        var broken = expectThrows(IllegalStateException.class, () -> install(kiwi,
                req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false).replace("\"echo:\" + text", "\"ECO \" + text"),
                        "", true, smoke("oi", null))));
        check(broken.getMessage().contains("regression case 1/1") && broken.getMessage().contains("echo:hi"), "old case failed: " + broken.getMessage());
        check(Files.readString(kiwi.resolve("tools/echo-tool/EchoTool.java")).contains("\"echo:\" + text"), "installed version untouched");
        String ok = install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"),
                echoTool(false).replace("// v1", "// v2"), "", true, smoke("oi", "echo:oi")));
        check(ok.contains("1 regression case(s) and 1 new"), "both ran: " + ok);
        String cases = Files.readString(suite);
        check(cases.contains("echo:hi") && cases.contains("echo:oi"), "suite grew: " + cases);
    }

    static void proposeAndApply() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false), "", false, smoke("hi", "echo:hi")));
        Path code = kiwi.resolve("tools/echo-tool/EchoTool.java");
        String before = Files.readString(code);
        var change = req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false).replace("// v1", "// v2"), "", false, smoke("x", "echo:x"));
        String r = PluginInstallerTool.propose(kiwi, MK8, change, null);
        String id = r.replaceAll("^proposal (\\S+) .*$", "$1");
        check(r.contains("smoke gate: passed (1 regression case(s)") && r.contains("diff: 2 file(s)"), "gated proposal: " + r);
        check(Files.readString(code).equals(before) && onlyChild(kiwi.resolve("tools"), "echo-tool"), "nothing installed, no staging left");
        String diff = Files.readString(kiwi.resolve("data/proposals/" + id + "/diff.txt"));
        check(diff.contains("-") && diff.contains("// v2") && diff.contains("+++ b/EchoTool.java") && diff.contains("echo:x"), "diff: " + diff);
        String applied = PluginInstallerTool.apply(kiwi, MK8, id, null);
        check(applied.startsWith("applied " + id) && Files.readString(code).contains("// v2"), "applied: " + applied);
        check(Files.readString(kiwi.resolve("data/proposals/" + id + "/previous/EchoTool.java")).equals(before), "previous kept");
        var again = expectThrows(IllegalStateException.class, () -> PluginInstallerTool.apply(kiwi, MK8, id, null));
        check(again.getMessage().contains("already applied"), "applied once: " + again.getMessage());
        var none = expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.propose(kiwi, MK8,
                req("tool", "new-tool", toolJson("new-tool", "EchoTool"), echoTool(false), "", false, smoke("x", null)), null));
        check(none.getMessage().contains("nothing installed"), "propose is only for installed plugins: " + none.getMessage());
        expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.apply(kiwi, MK8, "../../etc", null));
    }

    static void applyRefusesStale() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, reqPersona("helper", "v1", false));
        String r = PluginInstallerTool.propose(kiwi, MK8, reqPersona("helper", "v2", false), null);
        String id = r.replaceAll("^proposal (\\S+) .*$", "$1");
        check(Files.readString(kiwi.resolve("agents/helper/persona.md")).equals("v1"), "not installed by propose");
        Files.writeString(kiwi.resolve("agents/helper/persona.md"), "v1-edited");
        var stale = expectThrows(IllegalStateException.class, () -> PluginInstallerTool.apply(kiwi, MK8, id, null));
        check(stale.getMessage().contains("changed since"), "stale refused: " + stale.getMessage());
        check(Files.readString(kiwi.resolve("agents/helper/persona.md")).equals("v1-edited"), "untouched");
        var same = expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.propose(kiwi, MK8, reqPersona("helper", "v1-edited", false), null));
        check(same.getMessage().contains("changes nothing"), "empty proposal refused: " + same.getMessage());
    }

    static String proposeEchoV2(Path kiwi) throws Exception {
        install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false), "", false, smoke("hi", "echo:hi")));
        var change = req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false).replace("// v1", "// v2"), "", false, smoke("x", "echo:x"));
        return PluginInstallerTool.propose(kiwi, MK8, change, null).replaceAll("^proposal (\\S+) .*$", "$1");
    }

    static void rollbackRestores() throws Exception {
        Path kiwi = kiwiTree();
        Path code = kiwi.resolve("tools/echo-tool/EchoTool.java");
        String id = proposeEchoV2(kiwi);
        String before = Files.readString(code);
        var listed = PluginInstallerTool.proposals(kiwi, "proposed");
        check(listed.size() == 1 && id.equals(listed.get(0).get("id")) && String.valueOf(listed.get(0).get("change")).startsWith("diff: "),
                "a proposed one is listed with its change: " + listed);
        check("echo-tool".equals(listed.get(0).get("plugin")) && !listed.get(0).containsKey("logName")
                && List.of("tool.echo").equals(listed.get(0).get("capabilities")),
                "its id; no launch name, no logName: " + listed);
        String applied = PluginInstallerTool.apply(kiwi, MK8, id, null);
        check(applied.contains("reverta a proposta " + id), "apply says how to go back: " + applied);
        check(Files.readString(code).contains("// v2"), "v2 installed");
        String r = PluginInstallerTool.rollback(kiwi, id, null);
        check(r.startsWith("rolled back " + id) && Files.readString(code).equals(before), "v1 back: " + r);
        check(onlyChild(kiwi.resolve("tools"), "echo-tool"), "no staging or backup left");
        var again = expectThrows(IllegalStateException.class, () -> PluginInstallerTool.rollback(kiwi, id, null));
        check(again.getMessage().contains("is rolled_back"), "rolled back once: " + again.getMessage());
        var after = PluginInstallerTool.proposals(kiwi, "");
        check(after.size() == 1 && "rolled_back".equals(after.get(0).get("status")) && after.get(0).containsKey("rolledBackAt"), "listed as rolled back: " + after);
        check(PluginInstallerTool.proposals(kiwi, "applied").isEmpty(), "the status filters");
        expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.rollback(kiwi, "../../etc", null));
    }

    static void rollbackRefusals() throws Exception {
        Path kiwi = kiwiTree();
        Path code = kiwi.resolve("tools/echo-tool/EchoTool.java");
        String id = proposeEchoV2(kiwi);
        var proposed = expectThrows(IllegalStateException.class, () -> PluginInstallerTool.rollback(kiwi, id, null));
        check(proposed.getMessage().contains("only an applied proposal"), "not applied: " + proposed.getMessage());
        PluginInstallerTool.apply(kiwi, MK8, id, null);
        Path dir = kiwi.resolve("data/proposals/" + id);
        String v2 = Files.readString(code);
        Files.writeString(code, v2 + "\n// edited later");
        var changed = expectThrows(IllegalStateException.class, () -> PluginInstallerTool.rollback(kiwi, id, null));
        check(changed.getMessage().contains("changed since") && Files.readString(code).endsWith("// edited later"), "a later change is kept: " + changed.getMessage());
        Files.writeString(code, v2);
        Path prev = dir.resolve("previous/EchoTool.java");
        String old = Files.readString(prev);
        Files.writeString(prev, old + "\n// tampered");
        var tampered = expectThrows(IllegalStateException.class, () -> PluginInstallerTool.rollback(kiwi, id, null));
        check(tampered.getMessage().contains("not the version it was copied from"), "previous checked: " + tampered.getMessage());
        Files.writeString(prev, old);
        Path meta = dir.resolve("meta.json");
        String m = Files.readString(meta);
        Files.writeString(meta, m.replaceAll(",\\s*\"appliedHash\"\\s*:\\s*\"[0-9a-f]+\"", ""));
        var legacy = expectThrows(IllegalStateException.class, () -> PluginInstallerTool.rollback(kiwi, id, null));
        check(legacy.getMessage().contains("before rollback existed"), "applied by an older installer: " + legacy.getMessage());
        Files.writeString(meta, m);
        PluginInstallerTool.rollback(kiwi, id, null);
        check(Files.readString(code).equals(old), "with everything in order it rolls back");
    }

    static void agentChangeKeepsFiles() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, reqPersona("helper", "v1", false));
        Path agent = kiwi.resolve("agents/helper");
        Files.writeString(agent.resolve("mind.md"), "what I know");
        Files.writeString(agent.resolve("README.md"), "about me");
        String id = PluginInstallerTool.propose(kiwi, MK8, reqPersona("helper", "v2", false), null).replaceAll("^proposal (\\S+) .*$", "$1");
        String diff = Files.readString(kiwi.resolve("data/proposals/" + id + "/diff.txt"));
        check(diff.contains("persona.md") && !diff.contains("mind.md") && !diff.contains("README.md"), "only the persona changes: " + diff);
        PluginInstallerTool.apply(kiwi, MK8, id, null);
        check(Files.readString(agent.resolve("persona.md")).equals("v2"), "persona changed");
        check(Files.readString(agent.resolve("mind.md")).equals("what I know") && Files.readString(agent.resolve("README.md")).equals("about me"),
                "the agent's other files are kept");
        install(kiwi, reqPersona("helper", "v3", true));
        check(Files.isRegularFile(agent.resolve("mind.md")), "an overwrite keeps them too");
    }

    static String agentWith(String id, String agentBlock, String caps) {
        return "{\"id\":\"" + id + "\",\"type\":\"agent\",\"version\":\"1.0.0\",\"agent\":" + agentBlock
             + ",\"capabilities\":[" + caps + "],\"launch\":{\"command\":[\"jbang\",\"../../../../agent/Agent.java\",\".\"]}}";
    }

    static void agentChangeAccess() throws Exception {
        Path kiwi = kiwiTree();
        String cap = "{\"name\":\"agent.helper\",\"description\":\"helps\"}";
        install(kiwi, new PluginInstallerTool.Request("agent", "helper", agentWith("helper", "{\"toolTags\":[\"a\"]}", cap), "", "", "v1", false, null, false, ""));
        for (String wider : List.of("{\"toolTags\":[\"a\"],\"seeInternalTools\":true}", "{\"toolTags\":[\"a\",\"b\"]}", "{}", "{\"toolTags\":[\"*\"]}")) {
            var e = expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.propose(kiwi, MK8,
                    new PluginInstallerTool.Request("agent", "helper", agentWith("helper", wider, cap), "", "", "v2", false, null, false, ""), null));
            check(e.getMessage().contains("not allowed in a change"), wider + " refused: " + e.getMessage());
        }
        var dropped = expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.propose(kiwi, MK8,
                new PluginInstallerTool.Request("agent", "helper", agentWith("helper", "{\"toolTags\":[\"a\"]}", ""), "", "", "v2", false, null, false, ""), null));
        check(dropped.getMessage().contains("drops capabilities"), "a capability kept: " + dropped.getMessage());
        String ok = PluginInstallerTool.propose(kiwi, MK8,
                new PluginInstallerTool.Request("agent", "helper", agentWith("helper", "{\"toolTags\":[\"a\"],\"maxRounds\":4}", cap), "", "", "v2", false, null, false, ""), null);
        check(ok.startsWith("proposal p-helper-"), "the same access is fine: " + ok);
        check(kiwi.resolve("data/proposals").toFile().list().length == 1, "only the allowed change became a proposal");
    }

    // ── Bundles (a published plugin folder, e.g. from mk8.tools) ──────────────

    static void bundleInstalls() throws Exception {
        Path kiwi = kiwiTree();
        Path b = bundle(kiwi, "registry/echo-tool-1.0.0", "// v1");
        String r = install(kiwi, bundleReq("registry/echo-tool-1.0.0", false));
        check(r.contains("installed tools") && r.contains("smoke gate: passed (1 new") && r.contains("echo:a"), "gated by the bundle's case: " + r);
        Path dest = kiwi.resolve("tools/echo-tool");
        for (String f : List.of("plugin.json", "EchoTool.java", "Helper.java", "README.md", "regression.json"))
            check(Files.isRegularFile(dest.resolve(f)), "installed " + f);
        check(!Files.exists(b), "the workspace bundle is removed once installed");
        var again = expectThrows(IllegalStateException.class, () -> { bundle(kiwi, "registry/echo-tool-1.0.0", "// v1");
                install(kiwi, bundleReq("registry/echo-tool-1.0.0", false)); });
        check(again.getMessage().contains("already exists"), "an installed plugin is not replaced silently: " + again.getMessage());
    }

    static void bundleRefusals() throws Exception {
        Path kiwi = kiwiTree();
        Path b = bundle(kiwi, "registry/x", "// v1");
        Files.writeString(b.resolve(".env"), "K=v");
        expectThrows(SecurityException.class, () -> install(kiwi, bundleReq("registry/x", false)));
        Files.delete(b.resolve(".env"));
        Files.write(b.resolve("lib.jar"), new byte[]{1, 2});
        expectThrows(SecurityException.class, () -> install(kiwi, bundleReq("registry/x", false)));
        Files.delete(b.resolve("lib.jar"));
        expectThrows(SecurityException.class, () -> install(kiwi, bundleReq("../../x", false)));
        var mixed = expectThrows(IllegalArgumentException.class, () -> install(kiwi, new PluginInstallerTool.Request("tool", "",
                toolJson("echo-tool", "EchoTool"), "", "", "", false, null, false, "", "registry/x", null)));
        check(mixed.getMessage().contains("whole plugin"), "bundlePath alone: " + mixed.getMessage());
        var name = expectThrows(IllegalArgumentException.class, () -> install(kiwi, new PluginInstallerTool.Request("tool", "other",
                "", "", "", "", false, null, false, "", "registry/x", null)));
        check(name.getMessage().contains("id is 'echo-tool'"), "name must be the bundle's id: " + name.getMessage());
        check(emptyDir(kiwi.resolve("tools")), "nothing installed");
    }

    static void bundleProposeApply() throws Exception {
        Path kiwi = kiwiTree();
        bundle(kiwi, "registry/echo-tool-1.0.0", "// v1");
        install(kiwi, bundleReq("registry/echo-tool-1.0.0", false));
        Path code = kiwi.resolve("tools/echo-tool/EchoTool.java");
        Path b2 = bundle(kiwi, "registry/echo-tool-1.1.0", "// v2");
        String r = PluginInstallerTool.propose(kiwi, MK8, bundleReq("registry/echo-tool-1.1.0", false), null);
        String id = r.replaceAll("^proposal (\\S+) .*$", "$1");
        check(r.contains("smoke gate: passed (1 regression case(s)") && Files.readString(code).contains("// v1"), "proposed, not installed: " + r);
        check(!Files.exists(b2) && Files.isRegularFile(kiwi.resolve("data/proposals/" + id + "/bundle/Helper.java")), "the proposal keeps its own copy");
        String applied = PluginInstallerTool.apply(kiwi, MK8, id, null);
        check(applied.startsWith("applied " + id) && Files.readString(code).contains("// v2")
                && Files.isRegularFile(kiwi.resolve("tools/echo-tool/Helper.java")), "applied: " + applied);
    }

    /** A published-style bundle in workspace/: plugin.json, two sources, README.md, regression.json. */
    static Path bundle(Path kiwi, String rel, String mark) throws Exception {
        Path b = Files.createDirectories(kiwi.resolve("workspace").resolve(rel));
        Files.writeString(b.resolve("plugin.json"), toolJson("echo-tool", "EchoTool"));
        Files.writeString(b.resolve("EchoTool.java"), echoTool(false).replace("// v1", mark)
                .replace("import java.util.Map;", "//SOURCES Helper.java\nimport java.util.Map;")
                .replace("\"echo:\" + text", "Helper.PREFIX + text"));
        Files.writeString(b.resolve("Helper.java"), "class Helper { static final String PREFIX = \"echo:\"; }\n");
        Files.writeString(b.resolve("README.md"), "# Echo\n");
        Files.writeString(b.resolve("regression.json"),
                "{\"cases\":[{\"capability\":\"tool.echo\",\"input\":{\"text\":\"a\"},\"contains\":[\"echo:a\"]}]}");
        return b;
    }

    static PluginInstallerTool.Request bundleReq(String bundlePath, boolean overwrite) {
        return new PluginInstallerTool.Request("", "", "", "", "", "", overwrite, null, false, "", bundlePath, null);
    }

    static void unifiedDiff() throws Exception {
        var a = List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        var b = List.of("1", "2", "3", "4", "cinco", "6", "7", "8", "9", "10", "11");
        String d = PluginInstallerTool.unifiedDiff(a, b, 1);
        check(d.equals("@@ -4,3 +4,3 @@\n 4\n-5\n+cinco\n 6\n@@ -10,1 +10,2 @@\n 10\n+11\n"), "hunks: [" + d.replace("\n", "|") + "]");
        check(PluginInstallerTool.unifiedDiff(a, a, 3).isEmpty(), "no change, no hunk");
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
            public class EchoTool { // v1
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

    // ── Idempotency cache across people ───────────────────────────────────────

    static void cacheScopeRule() throws Exception {
        String base = "{\"id\":\"t\",\"type\":\"tool\",\"version\":\"1\",\"launch\":{\"command\":[\"jbang\",\"T.java\"]},%s"
                + "\"capabilities\":[{\"name\":\"tool.t\",\"idempotent\":true%s}]}";
        String secrets = "\"secrets\":[{\"key\":\"T_KEY\",\"prompt\":\"key\"}],";
        expectThrows(IllegalArgumentException.class,
                () -> PluginInstallerTool.parseAndValidatePluginJson(base.formatted(secrets, "")));
        PluginInstallerTool.parseAndValidatePluginJson(base.formatted(secrets, ",\"cacheScope\":\"session\""));
        PluginInstallerTool.parseAndValidatePluginJson(base.formatted(secrets, ",\"cacheScope\":\"Global\""));
        PluginInstallerTool.parseAndValidatePluginJson(base.formatted("", ""));   // no secrets: public data, as today
    }

    static void cacheScopeRepo() throws Exception {
        List<Path> manifests;
        try (var s = Files.walk(MK8)) {
            manifests = s.filter(p -> p.getFileName().toString().equals("plugin.json"))
                         .filter(p -> !p.toString().replace('\\', '/').matches(".*/(data|\\.git|node_modules)/.*"))
                         .toList();
        }
        check(manifests.size() > 10, "found the repository manifests (" + manifests.size() + ")");
        for (Path m : manifests) {
            try { PluginInstallerTool.validateCacheScope(KernelEvent.MAPPER.readTree(Files.readString(m))); }
            catch (IllegalArgumentException e) { throw new AssertionError(MK8.relativize(m) + ": " + e.getMessage()); }
        }
    }

    // ── Accounts: a key is one account (docs/kiwi/family-f5-plano.md) ───────────

    static void accountRule() throws Exception {
        Path kiwi = Files.createTempDirectory("mk8acct");
        Files.createDirectories(kiwi.resolve("tools/mail"));
        Files.writeString(kiwi.resolve("tools/mail/plugin.json"),
                "{\"id\":\"mail\",\"secrets\":[{\"key\":\"MAIL_PASS\",\"account\":[\"pessoal\"]},{\"key\":\"API\"}]}");
        String other = "{\"id\":\"%s\",\"secrets\":[{\"key\":\"%s\"%s}]}";
        var e = expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.validateAccounts(kiwi,
                KernelEvent.MAPPER.readTree(other.formatted("reader", "MAIL_PASS", ""))));
        check(e.getMessage().contains("mail") && e.getMessage().contains("pessoal"), "names the plugin and its account: " + e.getMessage());
        PluginInstallerTool.validateAccounts(kiwi, KernelEvent.MAPPER.readTree(other.formatted("reader", "MAIL_PASS", ",\"account\":[\"Pessoal\"]")));
        PluginInstallerTool.validateAccounts(kiwi, KernelEvent.MAPPER.readTree(other.formatted("reader", "API", ",\"account\":[\"casa\"]")));
        expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.validateAccounts(kiwi,
                KernelEvent.MAPPER.readTree(other.formatted("reader", "API", ",\"account\":[\"pessoal\",\"casa\"]"))));
        // Replacing the plugin itself is judged against the others only.
        PluginInstallerTool.validateAccounts(kiwi, KernelEvent.MAPPER.readTree(other.formatted("mail", "MAIL_PASS", "")));
    }

    static void accountRepo() throws Exception {
        Path kiwi = MK8.resolve("projects/t-kiwi");
        int n = 0;
        for (String dir : List.of("system", "tools")) {
            if (!Files.isDirectory(kiwi.resolve(dir))) continue;
            try (var s = Files.list(kiwi.resolve(dir))) {
                for (Path m : s.map(x -> x.resolve("plugin.json")).filter(Files::isRegularFile).toList()) {
                    try { PluginInstallerTool.validateAccounts(kiwi, KernelEvent.MAPPER.readTree(Files.readString(m))); n++; }
                    catch (IllegalArgumentException e) { throw new AssertionError(MK8.relativize(m) + ": " + e.getMessage()); }
                }
            }
        }
        check(n > 10, "checked the application's manifests (" + n + ")");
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

    // ── Remove, requires, check ───────────────────────────────────────────────

    static void removePlugin() throws Exception {
        Path kiwi = kiwiTree();
        install(kiwi, reqPersona("helper", "v1", false));
        Files.createDirectories(kiwi.resolve("data"));
        Files.writeString(kiwi.resolve("data/helper.json"), "{}");
        String r = PluginInstallerTool.remove(kiwi, "helper", false, null);
        check(!Files.exists(kiwi.resolve("agents/helper")) && emptyDir(kiwi.resolve("agents")), "folder gone, nothing left: " + r);
        check(r.contains("removed helper 1.0.0") && r.contains("data in data/ was kept") && Files.exists(kiwi.resolve("data/helper.json")), r);
        install(kiwi, reqPersona("helper", "v1", false));
        r = PluginInstallerTool.remove(kiwi, "helper", true, null);
        check(!Files.exists(kiwi.resolve("data/helper.json")) && r.contains("data deleted: data"), "purged: " + r);
        Path core = Files.createDirectories(kiwi.resolve("system/vault"));
        Files.writeString(core.resolve("plugin.json"), "{\"id\":\"vault\",\"type\":\"system\",\"version\":\"1.0.0\",\"core\":true}");
        var e = expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.remove(kiwi, "vault", false, null));
        check(e.getMessage().contains("core") && Files.exists(core.resolve("plugin.json")), e.getMessage());
        expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.remove(kiwi, "nobody", false, null));
        expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.remove(kiwi, "../x", false, null));
    }

    static void requiresChecked() throws Exception {
        Path kiwi = kiwiTree();
        var before = PluginInstallerTool.liveCapabilities;
        try {
            String needsPlugin = agentJson("needy").replace("\"version\":\"1.0.0\"", "\"version\":\"1.0.0\",\"requires\":{\"plugins\":[\"helper\"]}");
            var e = expectThrows(IllegalStateException.class, () -> install(kiwi, req("agent", "needy", needsPlugin, "", "", false, null)));
            check(e.getMessage().contains("the plugin helper") && emptyDir(kiwi.resolve("agents")), e.getMessage());
            install(kiwi, reqPersona("helper", "v1", false));
            install(kiwi, req("agent", "needy", needsPlugin, "", "", false, null));
            String future = agentJson("future").replace("\"version\":\"1.0.0\"", "\"version\":\"1.0.0\",\"requires\":{\"platform\":\">=99.0.0\"}");
            e = expectThrows(IllegalStateException.class, () -> install(kiwi, req("agent", "future", future, "", "", false, null)));
            check(e.getMessage().contains("the MK8 platform 99.0.0 or newer") && e.getMessage().contains("update MK8")
                    && !Files.exists(kiwi.resolve("agents/future")), e.getMessage());
            install(kiwi, req("agent", "today", agentJson("today").replace("\"version\":\"1.0.0\"",
                    "\"version\":\"1.0.0\",\"requires\":{\"platform\":\">=1.0.0\"}"), "", "", false, null));
            String withSecret = agentJson("keyed").replace("\"version\":\"1.0.0\"", "\"version\":\"1.0.0\",\"secrets\":[{\"key\":\"K\",\"prompt\":\"p\"}]");
            PluginInstallerTool.liveCapabilities = java.util.Set::of;
            e = expectThrows(IllegalStateException.class, () -> install(kiwi, req("agent", "keyed", withSecret, "", "", false, null)));
            check(e.getMessage().contains("the capability secret.get"), e.getMessage());
            PluginInstallerTool.liveCapabilities = () -> null;         // unknown (no kernel): not blocked
            install(kiwi, req("agent", "keyed", withSecret, "", "", false, null));
            PluginInstallerTool.liveCapabilities = () -> java.util.Set.of("secret.get");
            install(kiwi, req("agent", "keyed", withSecret, "", "", true, null));
        } finally { PluginInstallerTool.liveCapabilities = before; }
    }

    static void checkInstalled() throws Exception {
        Path kiwi = kiwiTree();
        JsonNode smoke = KernelEvent.MAPPER.readTree("{\"capability\":\"tool.echo\",\"input\":{\"text\":\"hi\"}}");
        install(kiwi, req("tool", "echo-tool", toolJson("echo-tool", "EchoTool"), echoTool(false), "", false, smoke));
        String before = Files.readString(kiwi.resolve("tools/echo-tool/EchoTool.java"));
        String r = PluginInstallerTool.check(kiwi, MK8, KernelEvent.MAPPER.readTree("{\"id\":\"echo-tool\"}"), null);
        check(r.startsWith("check passed: echo-tool 1.0.0 — build OK — smoke gate: passed"), r);
        check(onlyChild(kiwi.resolve("tools"), "echo-tool") && before.equals(Files.readString(kiwi.resolve("tools/echo-tool/EchoTool.java"))), "nothing changed");
        expectThrows(IllegalArgumentException.class, () -> PluginInstallerTool.check(kiwi, MK8, KernelEvent.MAPPER.readTree("{\"id\":\"nope\"}"), null));
    }
}
