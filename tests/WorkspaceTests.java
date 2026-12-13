///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/t-kiwi/tools/tool-filesystem/FileSystemTool.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * WorkspaceTests — workspace per agent (tools/filesystem): an isolated agent writes to its own
 * scratch, reads its scratch over the owner's workspace, and reaches the owner's workspace only
 * through tool.workspace.promote from a DAG.
 *
 * Run from the repository root:   jbang tests/WorkspaceTests.java
 */
public class WorkspaceTests {

    static int passed = 0, failed = 0;
    static Path ws, scratch;

    public static void main(String[] args) throws Exception {
        test("config: isolated agents read from the plugin's workspace block", WorkspaceTests::isolatedConfig);
        test("isolated: write lands in its scratch, not the workspace",         WorkspaceTests::writeGoesToScratch);
        test("isolated: reads overlay, append copies on write, delete own only", WorkspaceTests::overlayReads);
        test("isolated: a DAG task counts as its submitter (onBehalfOf)",      WorkspaceTests::onBehalfOf);
        test("others: unchanged, write straight to the workspace",            WorkspaceTests::othersUnchanged);
        test("promote: refused outside a DAG for the isolated agent",         WorkspaceTests::promoteNeedsDag);
        test("promote: from a DAG moves the file and announces it",          WorkspaceTests::promoteFromDag);
        test("promote: no silent overwrite, others name the agent, no traversal", WorkspaceTests::promoteGuards);
        test("pending: lists what waits in each scratch",                     WorkspaceTests::pendingListing);
        test("atomic: a reader never sees half a rewritten file (T1)",        WorkspaceTests::atomicWrites);
        test("version: a write from an old read is refused (T2, T3)",         WorkspaceTests::versionedWrites);
        test("version: two editors of one version, exactly one wins (T2)",    WorkspaceTests::versionRace);
        test("append: concurrent appends lose no line (T4)",                  WorkspaceTests::concurrentAppends);
        test("promote: overwrite is atomic for a reader (T9)",                WorkspaceTests::promoteAtomic);
        test("version: an isolated agent edits the file it read",            WorkspaceTests::isolatedVersion);
        test("contract: one relative path for every op; mk8/ reads the repo, never writes", WorkspaceTests::pathContract);
        test("ls details: includes subfolders, timestamps, newest-first, skips hidden/internal", WorkspaceTests::lsDetails);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void fresh() throws Exception {
        Path root = Files.createTempDirectory("mk8ws");
        ws = Files.createDirectories(root.resolve("workspace"));
        scratch = root.resolve("scratch");
        FileSystemTool.WORKSPACE = ws;
        FileSystemTool.SCRATCH = scratch;
        FileSystemTool.ISOLATED = Set.of("steward");
    }

    static void isolatedConfig() throws Exception {
        var cfg = KernelEvent.MAPPER.readTree("{\"workspace\":{\"isolated\":[\"steward\",\"Bad Id\",\"../x\",\"planner\"]}}");
        check(FileSystemTool.isolatedFrom(cfg).equals(Set.of("steward", "planner")), "valid ids only: " + FileSystemTool.isolatedFrom(cfg));
        check(FileSystemTool.isolatedFrom(KernelEvent.MAPPER.createObjectNode()).isEmpty(), "absent block: nobody isolated");
        var real = PluginConfigLoader.real();
        check(FileSystemTool.isolatedFrom(real).contains("steward"), "Kiwi isolates the steward");
    }

    static void writeGoesToScratch() throws Exception {
        fresh();
        var r = op("steward", null, "write", "workspace/notes/plan.md", "rascunho");
        check(r.type.equals("capability.result") && r.text.contains("scratch/steward"), "reply says where: " + r.text);
        check(Files.readString(scratch.resolve("steward/notes/plan.md")).equals("rascunho"), "in the scratch");
        check(!Files.exists(ws.resolve("notes/plan.md")), "owner's workspace untouched");
        check(r.announced.isEmpty(), "scratch writes are not announced");
    }

    static void overlayReads() throws Exception {
        fresh();
        Files.writeString(ws.resolve("diario.md"), "linha do dono\n");
        check(op("steward", null, "read", "workspace/diario.md", null).text.equals("linha do dono\n"), "owner's file readable");
        op("steward", null, "append", "workspace/diario.md", "linha do steward\n");
        check(Files.readString(ws.resolve("diario.md")).equals("linha do dono\n"), "owner's file unchanged by append");
        check(op("steward", null, "read", "workspace/diario.md", null).text.equals("linha do dono\nlinha do steward\n"),
                "its own copy wins on read");
        op("steward", null, "write", "novo.md", "x");
        String ls = op("steward", null, "ls", "", null).text;
        check(ls.contains("diario.md") && ls.contains("novo.md"), "ls is the union: " + ls);
        var del = op("steward", null, "delete", "workspace/novo.md", null);
        check(del.type.equals("capability.result") && !Files.exists(scratch.resolve("steward/novo.md")), "deletes its own");
        Files.writeString(ws.resolve("dono.md"), "y");
        var refused = op("steward", null, "delete", "workspace/dono.md", null);
        check(refused.type.equals("capability.error") && refused.text.contains("owner's file") && Files.exists(ws.resolve("dono.md")),
                "cannot delete the owner's file: " + refused.text);
        var esc = op("steward", null, "write", "workspace/../../fora.md", "z");
        check(esc.type.equals("capability.error") && esc.text.contains("traversal"), "traversal blocked: " + esc.text);
    }

    static void onBehalfOf() throws Exception {
        fresh();
        op("workflow", "steward", "write", "dag.md", "via dag");
        check(Files.exists(scratch.resolve("steward/dag.md")) && !Files.exists(ws.resolve("dag.md")), "DAG write went to the steward's scratch");
    }

    // ── Concurrency (docs/concorrencia.md C1/C2) ───────────────────────────────

    static void atomicWrites() throws Exception {
        fresh();
        String a = "a".repeat(400_000), b = "b".repeat(400_000);
        FileSystemTool.opWrite("big.txt", a);
        var torn = new java.util.concurrent.atomic.AtomicInteger();
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        Thread reader = Thread.ofPlatform().start(() -> {
            while (!stop.get()) {
                try {
                    String r = Files.readString(ws.resolve("big.txt"));
                    if (!(r.equals(a) || r.equals(b))) torn.incrementAndGet();
                } catch (Exception ignored) {}                 // Windows: a read racing the rename may fail, never be partial
            }
        });
        for (int i = 0; i < 40; i++) FileSystemTool.opWrite("big.txt", i % 2 == 0 ? b : a);
        stop.set(true); reader.join();
        check(torn.get() == 0, "no partial content seen (" + torn.get() + ")");
        try (var files = Files.list(ws)) {
            check(files.noneMatch(f -> f.getFileName().toString().endsWith(".tmp")), "no temp file left behind");
        }
    }

    static void versionedWrites() throws Exception {
        fresh();
        op("assistant", null, "write", "lista.md", "leite\n");
        var r1 = opIn("assistant", json("op", "read", "path", "workspace/lista.md", "withVersion", true));
        check(r1.text.equals("leite\n") && !r1.version.isBlank(), "read withVersion returns content and version");
        var plain = op("assistant", null, "read", "workspace/lista.md", null);
        check(plain.text.equals("leite\n") && plain.version.isBlank(), "a plain read is unchanged (no version)");
        var w1 = opIn("assistant", json("op", "write", "path", "lista.md", "content", "leite\npao\n", "version", r1.version));
        check(w1.type.equals("capability.result") && w1.text.contains("version"), "write with the current version: ok");
        var w2 = opIn("assistant", json("op", "write", "path", "lista.md", "content", "leite\novos\n", "version", r1.version));
        check(w2.type.equals("capability.error") && w2.text.contains("changed since you read it"), "write from the old read refused: " + w2.text);
        check(Files.readString(ws.resolve("lista.md")).equals("leite\npao\n"), "the first edit survived");
        var fresh = opIn("assistant", json("op", "write", "path", "nova.md", "content", "x", "version", "new"));
        check(fresh.type.equals("capability.result"), "version \"new\" creates a file that does not exist");
        var w3 = op("assistant", null, "write", "lista.md", "sem versao\n");
        check(w3.type.equals("capability.result") && Files.readString(ws.resolve("lista.md")).equals("sem versao\n"),
                "without version: last write wins, as before (T3)");
    }

    static void versionRace() throws Exception {
        fresh();
        op("assistant", null, "write", "compras.md", "base\n");
        String v = opIn("assistant", json("op", "read", "path", "workspace/compras.md", "withVersion", true)).version;
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        var refused = new java.util.concurrent.atomic.AtomicInteger();
        var start = new java.util.concurrent.CountDownLatch(1);
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            int n = i;
            ts.add(Thread.ofPlatform().start(() -> {
                try {
                    start.await();
                    var r = opIn("assistant", json("op", "write", "path", "compras.md", "content", "base\nitem" + n + "\n", "version", v));
                    (r.type.equals("capability.result") ? ok : refused).incrementAndGet();
                } catch (Exception e) { refused.incrementAndGet(); }
            }));
        }
        start.countDown();
        for (Thread t : ts) t.join();
        check(ok.get() == 1 && refused.get() == 7, "one editor wins, the others are told (ok " + ok.get() + ", refused " + refused.get() + ")");
    }

    static void concurrentAppends() throws Exception {
        fresh();
        int writers = 8, lines = 50;
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < writers; i++) {
            int n = i;
            ts.add(Thread.ofPlatform().start(() -> {
                for (int l = 0; l < lines; l++)
                    try { op("assistant", null, "append", "log.md", "w" + n + "-l" + l + "-" + "x".repeat(200) + "\n"); }
                    catch (Exception ignored) {}
            }));
        }
        for (Thread t : ts) t.join();
        var all = Files.readAllLines(ws.resolve("log.md"));
        check(all.size() == writers * lines, "every line present (" + all.size() + ")");
        check(all.stream().allMatch(l -> l.matches("w\\d+-l\\d+-x{200}")), "no line interleaved with another");
    }

    static void promoteAtomic() throws Exception {
        fresh();
        String a = "a".repeat(400_000), b = "b".repeat(400_000);
        Files.writeString(ws.resolve("relatorio.md"), a);
        var torn = new java.util.concurrent.atomic.AtomicInteger();
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        Thread reader = Thread.ofPlatform().start(() -> {
            while (!stop.get()) {
                try {
                    String r = Files.readString(ws.resolve("relatorio.md"));
                    if (!(r.equals(a) || r.equals(b))) torn.incrementAndGet();
                } catch (Exception ignored) {}
            }
        });
        for (int i = 0; i < 20; i++) {
            Files.createDirectories(scratch.resolve("steward"));
            Files.writeString(scratch.resolve("steward/relatorio.md"), i % 2 == 0 ? b : a);
            var r = promote("workflow", "steward", true, "{\"path\":\"relatorio.md\",\"overwrite\":true}");
            check(r.type.equals("capability.result"), "promote with overwrite: " + r.text);
        }
        stop.set(true); reader.join();
        check(torn.get() == 0, "no partial promoted file seen (" + torn.get() + ")");
    }

    static void pathContract() throws Exception {
        fresh();
        for (String who : List.of("writer", "steward")) {
            String f = "equipe/" + who + ".md";
            check(op(who, null, "write", f, "a\n").type.equals("capability.result"), who + " writes " + f);
            check(op(who, null, "read", f, null).text.equals("a\n"), who + " reads back what it wrote");
            check(op(who, null, "append", f, "b\n").type.equals("capability.result"), who + " appends");
            check(op(who, null, "read", f, null).text.equals("a\nb\n"), who + " reads the append");
            check(op(who, null, "exists", f, null).text.contains("true"), who + " exists: " + op(who, null, "exists", f, null).text);
            check(op(who, null, "ls", "equipe", null).text.contains(who + ".md"), who + " ls lists it");
            var miss = op(who, null, "read", "equipe/nada.md", null);
            check(miss.type.equals("capability.error") && miss.text.contains("workspace") && miss.text.contains("mk8/"),
                    who + " not found names the workspace and the mk8/ prefix: " + miss.text);
            var repo = op(who, null, "read", "mk8/kernel/KernelEvent.java", null);
            check(repo.type.equals("capability.result") && repo.text.contains("record KernelEvent("), who + " reads the repo with mk8/");
            var w = op(who, null, "write", "mk8/x.md", "no");
            check(w.type.equals("capability.error") && w.text.contains("read-only"), who + " cannot write mk8/: " + w.text);
            check(op(who, null, "read", "mk8/projects/Kiwi/mind/User.md", null).type.equals("capability.error"), who + " mk8/ hides mind/");
            check(op(who, null, "delete", f, null).type.equals("capability.result"), who + " deletes its file");
        }
    }

    static void isolatedVersion() throws Exception {
        fresh();
        Files.writeString(ws.resolve("plano.md"), "do dono\n");
        var r = opIn("steward", json("op", "read", "path", "workspace/plano.md", "withVersion", true));
        check(r.text.equals("do dono\n") && !r.version.isBlank(), "the steward reads the owner's file with its version");
        var w = opIn("steward", json("op", "write", "path", "workspace/plano.md", "content", "do steward\n", "version", r.version));
        check(w.type.equals("capability.result") && w.text.contains("scratch/steward"), "writes its copy in the scratch: " + w.text);
        var w2 = opIn("steward", json("op", "write", "path", "workspace/plano.md", "content", "outra\n", "version", r.version));
        check(w2.type.equals("capability.error"), "a second write from the same old read is refused");
        check(Files.readString(ws.resolve("plano.md")).equals("do dono\n"), "owner's file untouched");
    }

    static void othersUnchanged() throws Exception {
        fresh();
        var r = op("assistant", null, "write", "workspace/resposta.md", "ok");
        check(Files.readString(ws.resolve("resposta.md")).equals("ok") && !Files.exists(scratch), "straight to the workspace");
        check(r.announced.size() == 1, "announced as before");
        op("workflow", "assistant", "write", "r2.md", "ok");
        check(Files.exists(ws.resolve("r2.md")), "a DAG of a non-isolated agent too");
    }

    static void promoteNeedsDag() throws Exception {
        fresh();
        op("steward", null, "write", "relatorio.md", "conteudo");
        var r = promote("steward", null, false, "{\"path\":\"relatorio.md\"}");
        check(r.type.equals("capability.error") && r.text.contains("approval"), "direct promote refused: " + r.text);
        check(!Files.exists(ws.resolve("relatorio.md")) && Files.exists(scratch.resolve("steward/relatorio.md")), "nothing moved");
    }

    static void promoteFromDag() throws Exception {
        fresh();
        op("steward", null, "write", "relatorio.md", "conteudo");
        var r = promote("workflow", "steward", true, "{\"path\":\"workspace/relatorio.md\",\"agent\":\"planner\"}");
        check(r.type.equals("capability.result") && r.text.contains("workspace/relatorio.md"), "promoted: " + r.text);
        check(Files.readString(ws.resolve("relatorio.md")).equals("conteudo") && !Files.exists(scratch.resolve("steward/relatorio.md")),
                "moved; agent field ignored for the isolated caller");
        check(r.announced.size() == 1 && r.announced.get(0).path("path").asText().endsWith("relatorio.md"), "announced: " + r.announced);
    }

    static void promoteGuards() throws Exception {
        fresh();
        Files.writeString(ws.resolve("a.md"), "do dono");
        op("steward", null, "write", "a.md", "do steward");
        var exists = promote("workflow", "steward", true, "{\"path\":\"a.md\"}");
        check(exists.type.equals("capability.error") && exists.text.contains("already exists")
                && Files.readString(ws.resolve("a.md")).equals("do dono"), "no silent overwrite: " + exists.text);
        var renamed = promote("workflow", "steward", true, "{\"path\":\"a.md\",\"target\":\"a-steward.md\"}");
        check(renamed.type.equals("capability.result") && Files.readString(ws.resolve("a-steward.md")).equals("do steward"), "target name");
        op("steward", null, "write", "b.md", "b");
        var noAgent = promote("assistant", null, false, "{\"path\":\"b.md\"}");
        check(noAgent.type.equals("capability.error") && noAgent.text.contains("agent is required"), "others name the agent: " + noAgent.text);
        var byOwner = promote("assistant", null, false, "{\"path\":\"b.md\",\"agent\":\"steward\"}");
        check(byOwner.type.equals("capability.result") && Files.exists(ws.resolve("b.md")), "the owner (via assistant) brings it in");
        var bad = promote("assistant", null, false, "{\"path\":\"x.md\",\"agent\":\"../steward\"}");
        check(bad.type.equals("capability.error") && bad.text.contains("invalid agent"), "agent id checked: " + bad.text);
        op("steward", null, "write", "c.md", "c");
        var esc = promote("workflow", "steward", true, "{\"path\":\"c.md\",\"target\":\"../../fora.md\"}");
        check(esc.type.equals("capability.error") && esc.text.contains("traversal"), "target traversal blocked: " + esc.text);
    }

    static void pendingListing() throws Exception {
        fresh();
        op("steward", null, "write", "x/um.md", "1");
        op("steward", null, "write", "dois.md", "2");
        check(op("steward", null, "pending", "", null).text.equals("[\"dois.md\",\"x/um.md\"]"), "own pending");
        String all = op("assistant", null, "pending", "", null).text;
        check(all.equals("{\"steward\":[\"dois.md\",\"x/um.md\"]}"), "per agent for others: " + all);
    }

    static void lsDetails() throws Exception {
        fresh();
        Files.createDirectories(ws.resolve("dados"));
        Files.createDirectories(ws.resolve(".chat"));
        Files.createDirectories(ws.resolve("_regression"));
        Files.writeString(ws.resolve("antigo.md"), "old");
        Files.writeString(ws.resolve("dados/serie.csv"), "a;b\n1;2\n");
        Files.writeString(ws.resolve(".chat/skip.pdf"), "x");
        Files.writeString(ws.resolve("_regression/skip.png"), "x");
        Files.setLastModifiedTime(ws.resolve("antigo.md"),
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 120_000));

        // Default op:ls stays unchanged (flat list, alphabetical)
        String plain = op("assistant", null, "ls", "", null).text;
        check(plain.contains("\"antigo.md\"") && plain.contains("\"dados/\"") && !plain.contains("serie.csv"),
                "plain ls unchanged: " + plain);

        // details=true returns depth-2 non-hidden files newest-first with sizeKB and updatedAt
        var det = opIn("assistant", json("op", "ls", "path", "", "details", true));
        check(det.type.equals("capability.result"), "details ok: " + det.text);
        JsonNode arr = KernelEvent.MAPPER.readTree(det.text);
        check(arr.size() == 2, "hidden/internal skipped, got: " + det.text);
        check(arr.get(0).path("path").asText().equals("dados/serie.csv"), "newest first: " + det.text);
        check(arr.get(0).path("sizeKB").asLong() >= 1 && !arr.get(0).path("updatedAt").asText().isBlank(),
                "has metadata: " + det.text);
        check(arr.get(1).path("path").asText().equals("antigo.md"), "older second: " + det.text);

        // Isolated overlay shadows owner's file when details=true
        op("steward", null, "write", "antigo.md", "new scratch copy");
        var iso = opIn("steward", json("op", "ls", "path", "", "details", true));
        JsonNode isoArr = KernelEvent.MAPPER.readTree(iso.text);
        check(isoArr.size() == 2 && isoArr.get(0).path("path").asText().equals("antigo.md"),
                "isolated newest scratch copy shadows owner: " + iso.text);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    record Reply(String type, String text, List<JsonNode> announced, String version) {}

    static Reply op(String source, String onBehalfOf, String op, String path, String content) throws Exception {
        var in = KernelEvent.MAPPER.createObjectNode().put("op", op).put("path", path);
        if (content != null) in.put("content", content);
        var p = KernelEvent.MAPPER.createObjectNode().put("name", "tool.filesystem.op");
        p.set("input", in);
        if (onBehalfOf != null) p.put("onBehalfOf", onBehalfOf).put("workflowId", "wf-1");
        return send("capability.tool.filesystem.op", p.toString(), source);
    }

    /** An op with any input fields (e.g. version, withVersion). */
    static Reply opIn(String source, String inputJson) throws Exception {
        var p = KernelEvent.MAPPER.createObjectNode().put("name", "tool.filesystem.op");
        p.set("input", KernelEvent.MAPPER.readTree(inputJson));
        return send("capability.tool.filesystem.op", p.toString(), source);
    }

    static String json(Object... kv) throws Exception {
        var n = KernelEvent.MAPPER.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) n.putPOJO((String) kv[i], kv[i + 1]);
        return n.toString();
    }

    static Reply promote(String source, String onBehalfOf, boolean fromDag, String input) throws Exception {
        var p = KernelEvent.MAPPER.createObjectNode().put("name", "tool.workspace.promote");
        p.set("input", KernelEvent.MAPPER.readTree(input));
        if (onBehalfOf != null) p.put("onBehalfOf", onBehalfOf);
        if (fromDag) p.put("workflowId", "wf-1");
        return send("capability.tool.workspace.promote", p.toString(), source);
    }

    static Reply send(String type, String payload, String source) throws Exception {
        var out = new ByteArrayOutputStream();
        FileSystemTool.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation(type, payload, source, "c1", "s1")), out);
        String rtype = "", text = "", version = "";
        List<JsonNode> announced = new ArrayList<>();
        var in = new ByteArrayInputStream(out.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            JsonNode p = KernelEvent.MAPPER.readTree(e.path("payload").asText());
            switch (e.path("type").asText()) {
                case "capability.result" -> { rtype = "capability.result"; text = p.path("result").asText(); version = p.path("version").asText(""); }
                case "capability.error"  -> { rtype = "capability.error";  text = p.path("reason").asText(); }
                case "workspace.file.updated" -> announced.add(p);
                default -> {}
            }
        }
        return new Reply(rtype, text, announced, version);
    }

    static final class PluginConfigLoader {
        static JsonNode real() throws Exception {
            return KernelEvent.MAPPER.readTree(Files.readString(Path.of(System.getProperty("user.dir"))
                    .resolve("projects/t-kiwi/tools/tool-filesystem/plugin.json")));
        }
    }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
