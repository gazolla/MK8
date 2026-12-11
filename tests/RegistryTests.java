///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/tools/mk8-registry/RegistryTool.java
//SOURCES ../projects/Kiwi/system/plugin-installer/PluginInstallerTool.java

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
        if (!(args.length > 0 && args[0].equals("offline"))) {
            test("live: search finds the published plugins",            RegistryTests::liveSearch);
            test("live: fetch checks sha256; the installer gates the bundle", RegistryTests::liveFetchAndPropose);
        }
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void unpackLayouts() throws Exception {
        Path d = Files.createTempDirectory("reg").resolve("b");
        var names = RegistryTool.unpack(zip(Map.of("x-tool/plugin.json", "{}", "x-tool/X.java", "class X{}", "x-tool/sub/README.md", "#")), "x-tool", d);
        check(names.equals(List.of("X.java", "plugin.json", "sub/README.md")) && Files.isRegularFile(d.resolve("sub/README.md")), "nested: " + names);
        names = RegistryTool.unpack(zip(Map.of("plugin.json", "{}", "X.java", "class X{}")), "x-tool", d);
        check(names.equals(List.of("X.java", "plugin.json")) && !Files.exists(d.resolve("sub")), "root, folder replaced: " + names);
    }

    static void unpackRefusals() throws Exception {
        Path d = Files.createTempDirectory("reg").resolve("b");
        for (String bad : List.of("../evil.java", "x/../../evil.java", ".env", "a/.git/config", "_staging/x", "lib.jar",
                                  "run.sh", "/abs.java", "C:/win.java"))
            expectThrows(SecurityException.class, () -> RegistryTool.unpack(zip(Map.of("plugin.json", "{}", bad, "x")), "x", d));
        check(!Files.exists(d), "nothing unpacked");
        expectThrows(java.io.IOException.class, () -> RegistryTool.unpack(zip(Map.of("README.md", "#")), "x", d));
    }

    static void unpackLimits() throws Exception {
        Path d = Files.createTempDirectory("reg").resolve("b");
        Map<String, String> many = new TreeMap<>();
        for (int i = 0; i <= RegistryTool.MAX_FILES; i++) many.put("f" + i + ".txt", "x");
        many.put("plugin.json", "{}");
        var e = expectThrows(SecurityException.class, () -> RegistryTool.unpack(zip(many), "x", d));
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
        Path kiwi = MK8.resolve("projects/Kiwi");
        String proposal = null;
        try {
            check(Boolean.TRUE.equals(r.get("sha256Checked")) && ((List<String>) r.get("files")).contains("Gmail.java")
                    && r.get("next").toString().contains("bundlePath"), "fetched: " + r.get("files"));
            // The real tree has tools/gmail: the published bundle becomes a proposal (built + gated), never installed.
            String p = PluginInstallerTool.propose(kiwi, MK8, new PluginInstallerTool.Request("", "", "", "", "", "", false,
                    null, false, "", "", bundle), null);
            proposal = p.replaceAll("^proposal (\\S+) .*$", "$1");
            check(p.contains("smoke gate: passed") && p.contains("tool.gmail"), "gated: " + p);
        } finally {
            RegistryTool.deleteTree(bundle);
            if (proposal != null) RegistryTool.deleteTree(kiwi.resolve("data/proposals").resolve(proposal));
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
}
