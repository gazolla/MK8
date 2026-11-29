///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/system/context/ContextPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * ContextTests — the rules of Kiwi's identity files (system/context).
 *
 * Run from anywhere:   jbang tests/ContextTests.java
 * Exit code 0 = all passed, 1 = at least one failure.
 *
 * The plugin runs in-process on a throw-away mind/ folder with the real templates and the real
 * owners from its plugin.json; each call returns what it published (capability.result/error).
 */
public class ContextTests {

    static int passed = 0, failed = 0;
    static final Path PLUGIN_DIR = Path.of(System.getProperty("user.dir")).resolve("projects/Kiwi/system/context");

    public static void main(String[] args) throws Exception {
        ContextPlugin.templatesDir = PLUGIN_DIR.resolve("templates");
        ContextPlugin.configure(KernelEvent.MAPPER.readTree(PLUGIN_DIR.resolve("plugin.json").toFile()).path("context"));

        test("status: empty mind/ is not bootstrapped",                  ContextTests::emptyStatus);
        test("load: a missing file returns its template",                ContextTests::missingReturnsTemplate);
        test("save: each file has its own writers",                      ContextTests::ownersEnforced);
        test("soul: saved only when ratified, then status says so",      ContextTests::soulNeedsRatification);
        test("user: replaced whole, bootstrapped once soul is ratified", ContextTests::userAndBootstrap);
        test("journal: append-only, load returns only the last entries", ContextTests::journalTail);
        test("load/save: unknown scope refused",                         ContextTests::unknownScope);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    static void emptyStatus() throws Exception {
        fresh();
        JsonNode s = ok(call("status", "assistant", "{}"));
        check(!s.path("bootstrapped").asBoolean(), "not bootstrapped: " + s);
        check(!s.path("soul").path("exists").asBoolean(), "no soul yet");
        check(s.path("journal").path("entries").asInt() == 0, "no journal entries");
    }

    static void missingReturnsTemplate() throws Exception {
        fresh();
        JsonNode r = ok(call("load", "assistant", "{\"scope\":\"soul\"}"));
        check(r.path("template").asBoolean() && !r.path("exists").asBoolean(), "template flag: " + r);
        check(r.path("content").asText().contains("Restrições duras"), "Soul draft content returned");
        check(!Files.exists(ContextPlugin.mindDir.resolve("Soul.md")), "loading never creates the file");
    }

    static void ownersEnforced() throws Exception {
        fresh();
        String why = error(call("save", "assistant", "{\"scope\":\"goal\",\"content\":\"x\"}"));
        check(why != null && why.contains("steward"), "assistant cannot write goal: " + why);
        why = error(call("save", "steward", "{\"scope\":\"user\",\"content\":\"x\"}"));
        check(why != null && why.contains("assistant"), "steward cannot write user: " + why);
        why = error(call("save", "researcher", "{\"scope\":\"journal\",\"content\":\"x\"}"));
        check(why != null, "other agents cannot write the journal");
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\"}"));
        check(Files.readString(ContextPlugin.mindDir.resolve("Goal.md")).contains("ativo"), "steward wrote goal");
    }

    static void soulNeedsRatification() throws Exception {
        fresh();
        String why = error(call("save", "assistant", "{\"scope\":\"soul\",\"content\":\"# Soul\"}"));
        check(why != null && why.contains("ratif"), "unratified soul refused: " + why);
        check(!Files.exists(ContextPlugin.mindDir.resolve("Soul.md")), "nothing written");
        ok(call("save", "assistant", "{\"scope\":\"soul\",\"ratified\":true,"
                + "\"content\":\"<!-- draft: not ratified -->\\n# Soul\\nMissão: ajudar\"}"));
        String soul = Files.readString(ContextPlugin.mindDir.resolve("Soul.md"));
        check(soul.startsWith(ContextPlugin.RATIFIED_MARK), "ratified mark first: " + soul);
        check(!soul.contains("draft"), "draft mark removed");
        check(ok(call("status", "assistant", "{}")).path("soul").path("ratified").asBoolean(), "status: ratified");
    }

    static void userAndBootstrap() throws Exception {
        fresh();
        ok(call("save", "assistant", "{\"scope\":\"user\",\"content\":\"# User\\n- Idioma: pt\"}"));
        check(!ok(call("status", "assistant", "{}")).path("bootstrapped").asBoolean(), "user alone is not enough");
        ok(call("save", "assistant", "{\"scope\":\"soul\",\"ratified\":true,\"content\":\"# Soul\"}"));
        JsonNode s = ok(call("status", "assistant", "{}"));
        check(s.path("bootstrapped").asBoolean(), "bootstrapped");
        check(s.path("userProfile").asText().contains("Idioma: pt"), "status hands over the profile: " + s);
        ok(call("save", "assistant", "{\"scope\":\"user\",\"content\":\"# User\\n- Idioma: pt\\n- Estilo: curto\"}"));
        JsonNode u = ok(call("load", "assistant", "{\"scope\":\"user\"}"));
        check(u.path("exists").asBoolean() && u.path("content").asText().contains("curto"), "user replaced: " + u);
    }

    static void journalTail() throws Exception {
        fresh();
        for (int i = 1; i <= 5; i++)
            ok(call("save", "steward", "{\"scope\":\"journal\",\"kind\":\"decisao\",\"content\":\"passo " + i + "\\nlinha 2\"}"));
        JsonNode r = ok(call("load", "steward", "{\"scope\":\"journal\",\"limit\":2}"));
        String content = r.path("content").asText();
        check(r.path("totalEntries").asInt() == 5, "5 entries kept: " + r);
        check(content.contains("passo 4") && content.contains("passo 5") && !content.contains("passo 3"),
                "only the last 2: " + content);
        check(content.contains("decisao — passo 5") && content.contains("\n  linha 2"), "entry format: " + content);
        check(ok(call("status", "steward", "{}")).path("journal").path("entries").asInt() == 5, "status counts entries");
    }

    static void unknownScope() throws Exception {
        fresh();
        check(error(call("load", "assistant", "{\"scope\":\"secrets\"}")) != null, "load refused");
        check(error(call("save", "assistant", "{\"scope\":\"../x\",\"content\":\"x\"}")) != null, "save refused");
    }

    // ── Driving the plugin ────────────────────────────────────────────────────

    static void fresh() throws Exception {
        ContextPlugin.mindDir = Files.createTempDirectory("mk8mind").resolve("mind");
    }

    /** Invokes context.{op} as {@code caller}; returns the single published reply. */
    static JsonNode call(String op, String caller, String input) throws Exception {
        var bus = new ByteArrayOutputStream();
        String payload = "{\"name\":\"context." + op + "\",\"input\":" + input + "}";
        ContextPlugin.handle(KernelEvent.MAPPER.writeValueAsString(
                KernelEvent.withCorrelation("capability.context." + op, payload, caller, "c1", "s1")), bus);
        var in = new ByteArrayInputStream(bus.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {          // skip log.* frames
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().startsWith("capability.")) return e;
        }
        throw new AssertionError("no reply published");
    }

    /** The result of a capability.result reply (fails on an error). */
    static JsonNode ok(JsonNode reply) throws Exception {
        JsonNode p = KernelEvent.MAPPER.readTree(reply.path("payload").asText());
        check(reply.path("type").asText().equals("capability.result"), "expected a result, got " + reply);
        return p.path("result");
    }

    /** The reason of a capability.error reply, or null when it was a result. */
    static String error(JsonNode reply) throws Exception {
        if (!reply.path("type").asText().equals("capability.error")) return null;
        return KernelEvent.MAPPER.readTree(reply.path("payload").asText()).path("reason").asText();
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
