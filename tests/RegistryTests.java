///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/t-kiwi/tools/mk8-registry/RegistryTool.java
//SOURCES ../projects/t-kiwi/system/plugin-installer/PluginInstallerTool.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * RegistryTests — the mk8.tools bridge (tools/mk8-registry).
 *
 * Run from anywhere:   jbang tests/RegistryTests.java          (offline + live against mk8.tools)
 *                      jbang tests/RegistryTests.java offline  (no network)
 * The live part downloads the published gmail plugin and runs it through the installer as a
 * proposal (built and gate-checked on an isolated kernel); the proposal is then deleted — nothing
 * is installed.
 */
public class RegistryTests {

    static int passed = 0, failed = 0;
    static final Path MK8 = findMk8Root();

    public static void main(String[] args) {
        test("unpack: root or one <id>/ folder",                        RegistryTests::unpackLayouts);
        test("unpack: escaping, hidden, '_', binary, absolute refused",  RegistryTests::unpackRefusals);
        test("unpack: too many files refused, nothing kept",             RegistryTests::unpackLimits);
        test("describe: version, sha256, capabilities, secrets",         RegistryTests::describeEntry);
        test("inputs: id, version and type are checked",                 RegistryTests::inputs);
        test("versions: SemVer order; installed status against the registry", RegistryTests::versions);
        test("pack: helpers copied in (and theirs), guaranteed ones kept, same zip twice", RegistryTests::packSelfContained);
        test("pack: registry rules — README, regression, no secrets, secrets[].account; a system plugin may have no capabilities nor cases", RegistryTests::packRules);
        test("pack: an agent takes its shared team rules along (shared/team.md)", RegistryTests::packAgentTeam);
        test("requires: resolved transitively, dependencies first; what the registry lacks is named", RegistryTests::resolveDeps);
        test("authorship: app.json origin; an unchanged copy and a changed one of another author refused; own and new allowed", RegistryTests::authorship);
        test("pack: derivedFrom must be \"id@version\" and not the plugin itself", RegistryTests::packDerivedFrom);
        test("platform: VERSION read; requires.platform is a minimum, checked down the dependencies", RegistryTests::platform);
        if (!(args.length > 0 && args[0].equals("offline"))) {
            test("live: search finds the published plugins",            RegistryTests::liveSearch);
            test("live: fetch checks sha256; the installer gates the bundle", RegistryTests::liveFetchAndPropose);
        }
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void unpackLayouts() throws Exception {
        Path d = Files.createTempDirectory("reg").resolve("b");
        var names = RegistryClient.unpack(zip(Map.of("x-tool/plugin.json", "{}", "x-tool/X.java", "class X{}", "x-tool/sub/README.md", "#")), "x-tool", d);
        check(names.equals(List.of("X.java", "plugin.json", "sub/README.md")) && Files.isRegularFile(d.resolve("sub/README.md")), "nested: " + names);
        names = RegistryClient.unpack(zip(Map.of("plugin.json", "{}", "X.java", "class X{}")), "x-tool", d);
        check(names.equals(List.of("X.java", "plugin.json")) && !Files.exists(d.resolve("sub")), "root, folder replaced: " + names);
    }

    static void unpackRefusals() throws Exception {
        Path d = Files.createTempDirectory("reg").resolve("b");
        for (String bad : List.of("../evil.java", "x/../../evil.java", ".env", "a/.git/config", "_staging/x", "lib.jar",
                                  "run.sh", "/abs.java", "C:/win.java"))
            expectThrows(SecurityException.class, () -> RegistryClient.unpack(zip(Map.of("plugin.json", "{}", bad, "x")), "x", d));
        check(!Files.exists(d), "nothing unpacked");
        expectThrows(java.io.IOException.class, () -> RegistryClient.unpack(zip(Map.of("README.md", "#")), "x", d));
    }

    static void unpackLimits() throws Exception {
        Path d = Files.createTempDirectory("reg").resolve("b");
        Map<String, String> many = new TreeMap<>();
        for (int i = 0; i <= RegistryClient.MAX_FILES; i++) many.put("f" + i + ".txt", "x");
        many.put("plugin.json", "{}");
        var e = expectThrows(SecurityException.class, () -> RegistryClient.unpack(zip(many), "x", d));
        check(e.getMessage().contains("more than"), e.getMessage());
        check(!Files.exists(d), "nothing kept");
    }

    static void describeEntry() throws Exception {
        JsonNode d = KernelEvent.MAPPER.readTree("""
            {"id":"w","type":"tool","latestVersion":"1.1.0","description":"d","repositoryUrl":"r","verified":false,"downloads":3,
             "author":{"username":"ana"},
             "versions":[{"version":"1.1.0","sha256":"aa","sizeBytes":10,"createdAt":"t2"},{"version":"1.0.0","sha256":"bb","sizeBytes":9,"createdAt":"t1"}],
             "version":{"version":"1.1.0","sha256":"aa","manifest":{"capabilities":[{"name":"tool.w","description":"wd"}],
                        "secrets":[{"key":"W_KEY","prompt":"p"}],"requires":{"plugins":["x"]}}}}""");
        var r = RegistryTool.describe(d, "", Set.of("w"));
        check(r.get("version").equals("1.1.0") && r.get("sha256").equals("aa") && r.get("author").equals("ana"), "latest: " + r);
        check(r.get("secrets").equals(List.of("W_KEY")) && r.get("installed").equals(true) && r.containsKey("requires"), "manifest: " + r);
        var old = RegistryTool.describe(d, "1.0.0", Set.of());
        check(old.get("sha256").equals("bb") && !old.containsKey("capabilities") && old.get("installed").equals(false), "old version: " + old);
        expectThrows(IllegalArgumentException.class, () -> RegistryTool.describe(d, "9.9.9", Set.of()));
    }

    static void inputs() throws Exception {
        var m = KernelEvent.MAPPER;
        expectThrows(IllegalArgumentException.class, () -> RegistryTool.idOf(m.readTree("{\"id\":\"../etc\"}")));
        expectThrows(IllegalArgumentException.class, () -> RegistryTool.idOf(m.readTree("{\"id\":\"Gmail\"}")));
        check(RegistryTool.idOf(m.readTree("{\"id\":\" gmail-watch \"}")).equals("gmail-watch"), "id trimmed");
        expectThrows(IllegalArgumentException.class, () -> RegistryTool.versionOf(m.readTree("{\"version\":\"1.0\"}")));
        expectThrows(IllegalArgumentException.class, () -> RegistryTool.typeOf(m.readTree("{\"type\":\"plugin\"}")));
        check(RegistryTool.param("q", "e mail&x").equals("&q=e+mail%26x"), "query encoded");
    }

    // ── Live (mk8.tools) ──────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    static void liveSearch() throws Exception {
        var r = (Map<String, Object>) RegistryTool.search(KernelEvent.MAPPER.readTree("{\"query\":\"email\"}"));
        var ids = ((List<Map<String, Object>>) r.get("plugins")).stream().map(p -> p.get("id")).toList();
        check(ids.contains("gmail") && ids.contains("gmail-watch") && !r.containsKey("note"), "email: " + ids);
        r = (Map<String, Object>) RegistryTool.search(KernelEvent.MAPPER.readTree("{\"query\":\"e-mail zzz\"}"));
        check(r.containsKey("note") && !((List<?>) r.get("plugins")).isEmpty(), "no match → whole catalog: " + r.get("note"));
    }

    @SuppressWarnings("unchecked")
    static void liveFetchAndPropose() throws Exception {
        var r = (Map<String, Object>) RegistryTool.fetch(KernelEvent.MAPPER.readTree("{\"id\":\"gmail\"}"));
        Path bundle = Workspace.ROOT.resolve((String) r.get("bundlePath"));
        Path kiwi = MK8.resolve("projects/t-kiwi");
        String proposal = null;
        // t-kiwi holds the published gmail as it is: the installed copy is made to differ (its README),
        // so the published bundle is a change to propose — restored at the end.
        Path readme = kiwi.resolve("tools/gmail/README.md");
        String readmeText = Files.readString(readme);
        Files.writeString(readme, readmeText + "\nA local note.\n");
        try {
            check(Boolean.TRUE.equals(r.get("sha256Checked")) && ((List<String>) r.get("files")).contains("Gmail.java")
                    && r.get("next").toString().contains("bundlePath"), "fetched: " + r.get("files"));
            // The real tree has tools/gmail: the published bundle becomes a proposal (built + gated), never installed.
            String p = PluginInstallerTool.propose(kiwi, MK8, new PluginInstallerTool.Request("", "", "", "", "", "", false,
                    null, false, "", "", bundle), null);
            proposal = p.replaceAll("^proposal (\\S+) .*$", "$1");
            check(p.contains("smoke gate: passed") && p.contains("tool.gmail"), "gated: " + p);
        } finally {
            RegistryClient.deleteTree(bundle);
            if (proposal != null) RegistryClient.deleteTree(kiwi.resolve("data/proposals").resolve(proposal));
            Files.writeString(readme, readmeText);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    static byte[] zip(Map<String, String> files) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var z = new ZipOutputStream(bytes)) {
            for (var e : files.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue().getBytes());
                z.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) { if (!cond) throw new AssertionError(what); }

    static <T extends Throwable> T expectThrows(Class<T> type, Body body) {
        try { body.run(); }
        catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError("expected " + type.getSimpleName() + " got " + t);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    static Path findMk8Root() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.exists(p.resolve("kernel/Kernel.java"))) return p;
        throw new IllegalStateException("run from inside the MK8 repository");
    }

    static void versions() {
        check(Plugins.compareVersions("1.10.0", "1.9.9") > 0 && Plugins.compareVersions("1.0.0", "1.0.0-beta.1") > 0
                && Plugins.compareVersions("1.0.0-beta.2", "1.0.0-beta.10") < 0 && Plugins.compareVersions("2.0.0+b1", "2.0.0") == 0
                && Plugins.compareVersions("1.0.0-alpha", "1.0.0-beta") < 0, "semver");
        check(RegistryTool.statusOf(null, "1.0.0").equals("not-published") && RegistryTool.statusOf("1.1.0", "1.0.0").equals("update-available")
                && RegistryTool.statusOf("1.0.0", "1.0.1").equals("changed-here") && RegistryTool.statusOf("1.0.0", "1.0.0").equals("published"), "status");
    }

    /** An application tree with helpers/ and one tool that uses two helpers (one guaranteed). */
    static Path app() throws Exception {
        Path a = Files.createTempDirectory("pack").resolve("app");
        Path h = Files.createDirectories(a.resolve("helpers")), t = Files.createDirectories(a.resolve("tools/x-tool"));
        Files.writeString(h.resolve("KernelClient.java"), "class KernelClient {}");
        Files.writeString(h.resolve("Workspace.java"), "class Workspace {}");
        Files.writeString(h.resolve("Pairing.java"), "//SOURCES KernelClient.java\n//SOURCES Other.java\nclass Pairing {}");
        Files.writeString(h.resolve("Other.java"), "class Other {}");
        Files.writeString(t.resolve("XTool.java"), "///usr/bin/env jbang\n//SOURCES ../../../../kernel/KernelEvent.java\n"
                + "//SOURCES ../../helpers/Workspace.java\n//SOURCES ../../helpers/Pairing.java\npublic class XTool {}");
        Files.writeString(t.resolve("plugin.json"), "{\"id\":\"x-tool\",\"type\":\"tool\",\"version\":\"1.2.0\",\"description\":\"x\","
                + "\"launch\":{\"command\":[\"jbang\",\"XTool.java\"]},\"capabilities\":[{\"name\":\"tool.x\",\"description\":\"d\",\"triggerEvent\":\"capability.tool.x\",\"inputSchema\":{},\"outputSchema\":{}}]}");
        Files.writeString(t.resolve("README.md"), "# X");
        Files.writeString(t.resolve("regression.json"), "{\"cases\":[]}");
        Files.writeString(t.resolve(".env"), "K=v");
        Files.createDirectories(t.resolve("_staging-old"));
        Files.writeString(t.resolve("_staging-old/junk.txt"), "x");
        return a;
    }

    static void packSelfContained() throws Exception {
        Path a = app(), out = a.resolve("workspace/publish");
        Files.createDirectories(out);
        var k = RegistryTool.pack(a, Plugins.find(a, "x-tool"), out);
        check(k.files().equals(List.of("Other.java", "Pairing.java", "README.md", "XTool.java", "plugin.json", "regression.json")), "files: " + k.files());
        String x = Files.readString(k.dir().resolve("XTool.java")), p = Files.readString(k.dir().resolve("Pairing.java"));
        check(x.contains("//SOURCES Pairing.java") && x.contains("//SOURCES ../../helpers/Workspace.java") && x.contains("../../../../kernel/KernelEvent.java"), x);
        check(p.contains("//SOURCES ../../helpers/KernelClient.java") && p.contains("//SOURCES Other.java"), p);
        check(k.zip().getFileName().toString().equals("x-tool-1.2.0.zip"), "zip name");
        check(RegistryTool.pack(a, Plugins.find(a, "x-tool"), out).sha256().equals(k.sha256()), "same files, same sha256");
        var names = RegistryClient.unpack(Files.readAllBytes(k.zip()), "x-tool", a.resolve("workspace/back"));
        check(names.equals(k.files()), "the zip unpacks as the registry expects: " + names);
    }

    static void authorship() throws Exception {
        Path a = app(), out = Files.createDirectories(a.resolve("workspace/publish"));
        // The version downloaded from mk8.tools: the package as it was published
        var k = RegistryTool.pack(a, Plugins.find(a, "x-tool"), out);
        byte[] original = Files.readAllBytes(k.zip());
        RegistryClient.deleteTree(k.dir());

        check(RegistryTool.origin(a, "x-tool") == null, "no app.json: made here");
        Files.writeString(a.resolve("app.json"), """
            {"name":"t","recipe":"r@1.0.0","plugins":{
              "x-tool":{"version":"1.2.0","type":"tool","author":"alice","sha256":"%s","origin":"mk8.tools"},
              "y-tool":{"version":"1.0.0","type":"tool","author":"","origin":"here"}}}""".formatted(RegistryClient.sha256(original)));
        var o = RegistryTool.origin(a, "x-tool");
        check(o != null && o.author().equals("alice") && o.version().equals("1.2.0"), "origin: " + o);
        check(RegistryTool.origin(a, "y-tool") == null && RegistryTool.origin(a, "z-tool") == null, "not from mk8.tools: no origin");

        // Packed again as installed: no difference (CRLF is not one)
        Path xt = a.resolve("tools/x-tool/XTool.java");
        Files.writeString(xt, Files.readString(xt).replace("\n", "\r\n"));
        k = RegistryTool.pack(a, Plugins.find(a, "x-tool"), out);
        var diff = RegistryTool.differences(k.dir(), original, "x-tool");
        check(diff.isEmpty(), "unchanged: " + diff);
        String r = RegistryTool.authorship("x-tool", o, "bob", diff);
        check(r != null && r.contains("nothing to publish") && r.contains("@alice"), "another author, unchanged: " + r);
        RegistryClient.deleteTree(k.dir());

        // Changed and added
        Files.writeString(xt, Files.readString(xt) + "\n// bob's change\n");
        Files.writeString(a.resolve("tools/x-tool/Extra.md"), "more");
        k = RegistryTool.pack(a, Plugins.find(a, "x-tool"), out);
        diff = RegistryTool.differences(k.dir(), original, "x-tool");
        check(diff.contains("changed: XTool.java") && diff.contains("added: Extra.md") && diff.size() == 2, "differences: " + diff);
        r = RegistryTool.authorship("x-tool", o, "Bob", diff);
        check(r != null && r.contains("cannot publish it as x-tool") && r.contains("\"derivedFrom\": \"x-tool@1.2.0\"")
                && r.contains("x-tool-bob") && r.contains("changed: XTool.java"), "a derivative is explained: " + r);

        // Its author may; so may anyone when the registry cannot say who the token is
        check(RegistryTool.authorship("x-tool", o, "ALICE", diff) == null, "the author (case ignored)");
        check(RegistryTool.authorship("x-tool", o, null, diff) == null, "unknown account: the registry decides");
        check(RegistryTool.authorship("x-tool", null, "bob", diff) == null, "made here");
        RegistryClient.deleteTree(k.dir());

        // A removed file is a difference too
        Path back = Files.createTempDirectory("mk8pack");
        RegistryClient.unpack(original, "x-tool", back);
        Files.delete(back.resolve("Other.java"));
        check(RegistryTool.differences(back, original, "x-tool").equals(List.of("removed: Other.java")), "removed");
        RegistryClient.deleteTree(back);
    }

    static void packDerivedFrom() throws Exception {
        Path a = app(), out = Files.createDirectories(a.resolve("workspace/publish")), pj = a.resolve("tools/x-tool/plugin.json");
        String base = Files.readString(pj);
        for (String[] c : List.of(new String[]{"\"x-tool\"", "must name the original"}, new String[]{"\"Other@1.0.0\"", "must name the original"},
                new String[]{"\"other@latest\"", "must name the original"}, new String[]{"7", "must name the original"},
                new String[]{"\"x-tool@1.0.0\"", "names the plugin itself"})) {
            Files.writeString(pj, base.replaceFirst("\\{", "{\"derivedFrom\":" + c[0] + ","));
            var e = expectThrows(IllegalStateException.class, () -> RegistryTool.pack(a, Plugins.find(a, "x-tool"), out));
            check(e.getMessage().contains(c[1]), c[0] + " → " + e.getMessage());
        }
        Files.writeString(pj, base.replaceFirst("\\{", "{\"derivedFrom\":\"weather-tool@1.0.0\","));
        var k = RegistryTool.pack(a, Plugins.find(a, "x-tool"), out);
        check(Files.readString(k.dir().resolve("plugin.json")).contains("\"derivedFrom\":\"weather-tool@1.0.0\""), "kept in the package");
    }

    static void packAgentTeam() throws Exception {
        Path a = app(), out = Files.createDirectories(a.resolve("workspace/publish")), ag = Files.createDirectories(a.resolve("agents/x-agent"));
        Files.writeString(a.resolve("agents/team.md"), "## How I work in a team");
        Files.writeString(ag.resolve("persona.md"), "# X");
        Files.writeString(ag.resolve("README.md"), "# x-agent");
        Files.writeString(ag.resolve("plugin.json"), """
            {"id":"x-agent","type":"agent","version":"1.0.0","description":"An agent.",
             "launch":{"command":["jbang","../../../../agent/Agent.java","."]},
             "agent":{"skillsDir":".","include":["../team.md"]},
             "capabilities":[{"name":"agent.x","description":"Does x.","inputSchema":{"type":"object"},"outputSchema":{"type":"object"}}]}
            """);
        var k = RegistryTool.pack(a, Plugins.find(a, "x-agent"), out);
        check(k.files().contains("shared/team.md"), "the shared rules travel with the agent: " + k.files());
        check(Files.readString(k.dir().resolve("plugin.json")).contains("\"include\":[\"shared/team.md\"]"), "include points into the package");
        check(Files.readString(a.resolve("agents/x-agent/plugin.json")).contains("../team.md"), "the installed agent is untouched");
    }

    static void resolveDeps() throws Exception {
        var M = KernelEvent.MAPPER;
        Map<String, JsonNode> registry = new HashMap<>();
        java.util.function.BiConsumer<String, String> pub = (id, req) -> {
            try { registry.put(id, M.readTree("{\"id\":\"" + id + "\",\"version\":{\"manifest\":{\"requires\":" + req + "}}}")); }
            catch (Exception e) { throw new RuntimeException(e); }
        };
        pub.accept("creator", "{\"plugins\":[\"coder\",\"plugin-installer\"]}");
        pub.accept("coder", "{\"capabilities\":[\"tool.files.op\"]}");
        pub.accept("files-tool", "{}");
        pub.accept("tool-search", "{}");
        JsonNode catalog = M.readTree("[{\"id\":\"files-tool\",\"capabilities\":[\"tool.files.op\"]},{\"id\":\"tool-search\",\"capabilities\":[\"tool.search.query\"]}]");
        var d = RegistryClient.resolve(M.readTree("{\"plugins\":[\"coder\",\"plugin-installer\"]}"), "creator",
                Set.of("plugin-installer"), Set.of(), registry::get, () -> catalog);
        check(d.fetch().equals(List.of("files-tool", "coder")) && d.app().isEmpty(), "transitive, dependencies first: " + d);
        d = RegistryClient.resolve(M.readTree("{\"plugins\":[\"coder\"]}"), "creator", Set.of(), Set.of("tool.files.op"), registry::get, () -> catalog);
        check(d.fetch().equals(List.of("coder")), "a capability already here needs nothing: " + d);
        d = RegistryClient.resolve(M.readTree("{\"plugins\":[\"workflow\",\"tool-search\"],\"capabilities\":[\"tool.none\"]}"), "steward",
                Set.of(), Set.of(), registry::get, () -> catalog);
        check(d.fetch().equals(List.of("tool-search")), "what the registry has is fetched: " + d);
        check(d.app().size() == 2 && d.app().get(0).contains("workflow") && d.app().get(0).contains("part of the application")
                && d.app().get(1).contains("tool.none"), "what it lacks is named: " + d.app());
        check(RegistryClient.resolve(M.readTree("{}"), "x", Set.of(), Set.of(), registry::get, () -> catalog).fetch().isEmpty(), "no requires, nothing");
    }

    static void platform() throws Exception {
        var M = KernelEvent.MAPPER;
        JsonNode none = M.readTree("[]");
        Path root = Files.createTempDirectory("mk8root");
        check(Plugins.platformVersion(root).equals("0.0.0"), "no VERSION: 0.0.0");
        Files.writeString(root.resolve("VERSION"), "\n1.4.2\n");
        check(Plugins.platformVersion(root).equals("1.4.2"), "VERSION read: " + Plugins.platformVersion(root));
        Files.writeString(root.resolve("VERSION"), "banana");
        check(Plugins.platformVersion(root).equals("0.0.0"), "unreadable VERSION: 0.0.0");
        check(Plugins.platformVersion(Path.of("..").toAbsolutePath().normalize()).matches("\\d+\\.\\d+\\.\\d+"), "this MK8 has a VERSION");
        check(Plugins.platformGap(M.readTree("{}"), "1.0.0") == null, "no requirement, no gap");
        check(Plugins.platformGap(M.readTree("{\"platform\":\">=1.0.0\"}"), "1.0.0") == null, "equal is enough");
        check(Plugins.platformGap(M.readTree("{\"platform\":\"1.2.0\"}"), "1.10.0") == null, "a bare version is a minimum; 1.10 > 1.2");
        String gap = Plugins.platformGap(M.readTree("{\"platform\":\">=2.0.0\"}"), "1.9.9");
        check(gap != null && gap.contains("2.0.0") && gap.contains("1.9.9") && gap.contains("update MK8"), "older refused: " + gap);
        check(Plugins.platformGap(M.readTree("{\"platform\":\">=2.0.0-beta.1\"}"), "2.0.0") == null, "a release meets its pre-release");
        gap = Plugins.platformGap(M.readTree("{\"platform\":\"latest\"}"), "9.9.9");
        check(gap != null && gap.contains("unreadable"), "a typo is refused, not ignored: " + gap);
        Map<String, JsonNode> registry = Map.of(
                "new-dep", M.readTree("{\"id\":\"new-dep\",\"version\":{\"manifest\":{\"requires\":{\"platform\":\">=3.0.0\"}}}}"));
        var d = RegistryClient.resolve(M.readTree("{\"platform\":\">=1.0.0\",\"plugins\":[\"new-dep\"]}"), "agent-x",
                Set.of(), Set.of(), registry::get, () -> none, "2.0.0");
        check(d.app().size() == 1 && d.app().get(0).contains("3.0.0") && d.app().get(0).contains("needed by new-dep"),
                "a dependency that needs a newer platform is named: " + d.app());
        d = RegistryClient.resolve(M.readTree("{\"platform\":\">=5.0.0\"}"), "agent-x", Set.of(), Set.of(), registry::get, () -> none, "2.0.0");
        check(d.app().size() == 1 && d.app().get(0).contains("needed by agent-x"), "the plugin itself: " + d.app());
    }

    static void packRules() throws Exception {
        Path a = app(), out = Files.createDirectories(a.resolve("workspace/publish")), t = a.resolve("tools/x-tool");
        Files.delete(t.resolve("README.md"));
        Files.delete(t.resolve("regression.json"));
        Files.writeString(t.resolve("Keys.txt"), "token = \"sk-abcdefghijklmnopqrstuvwxyz123456\"");
        var e = expectThrows(IllegalStateException.class, () -> RegistryTool.pack(a, Plugins.find(a, "x-tool"), out));
        check(e.getMessage().contains("README.md is missing") && e.getMessage().contains("regression.json is missing")
                && e.getMessage().contains("Keys.txt: looks like a literal secret"), e.getMessage());
        check(!Files.exists(out.resolve("x-tool")), "nothing left behind");

        // A system plugin: no capabilities and no regression.json are allowed; the README is not.
        Path s = a.resolve("system/x-observer");
        Files.createDirectories(s);
        Files.writeString(s.resolve("plugin.json"), """
            {"id":"x-observer","type":"system","version":"1.0.0","description":"watches",
             "launch":{"name":"X","command":["jbang","Observer.java"]},"observe":true}""");
        Files.writeString(s.resolve("Observer.java"), "///usr/bin/env jbang \"$0\" \"$@\" ; exit $?\nclass Observer {}\n");
        e = expectThrows(IllegalStateException.class, () -> RegistryTool.pack(a, Plugins.find(a, "x-observer"), out));
        check(e.getMessage().contains("README.md is missing") && !e.getMessage().contains("no capabilities")
                && !e.getMessage().contains("regression.json"), "system: only the README is asked: " + e.getMessage());
        Files.writeString(s.resolve("README.md"), "# x-observer\nWatches.\n");
        check(RegistryTool.pack(a, Plugins.find(a, "x-observer"), out).files().contains("plugin.json"), "then it packs");

        // Secrets: whose key it is ("account", the vault's rule) is allowed; anything else is not.
        String pj = Files.readString(s.resolve("plugin.json"));
        Files.writeString(s.resolve("plugin.json"), pj.replace("\"observe\":true", "\"observe\":true,\"secrets\":["
                + "{\"key\":\"MAIL_PASSWORD\",\"prompt\":\"p\",\"account\":[\"pessoal\"]},{\"key\":\"HOUSE_KEY\",\"prompt\":\"p\",\"account\":[\"pessoal\",\"casa\"]}]"));
        check(RegistryTool.pack(a, Plugins.find(a, "x-observer"), out).files().contains("plugin.json"), "account [pessoal] / [pessoal, casa] packs");
        Files.writeString(s.resolve("plugin.json"), pj.replace("\"observe\":true", "\"observe\":true,\"secrets\":["
                + "{\"key\":\"K\",\"prompt\":\"p\",\"account\":[\"vizinho\"]},{\"key\":\"V\",\"prompt\":\"p\",\"value\":\"x\"}]"));
        e = expectThrows(IllegalStateException.class, () -> RegistryTool.pack(a, Plugins.find(a, "x-observer"), out));
        check(e.getMessage().contains("account is a list") && e.getMessage().contains("field 'value' is not allowed"), e.getMessage());
    }
}
