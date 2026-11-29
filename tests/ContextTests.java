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
        test("search: relevant entries only, accents and prefixes",      ContextTests::searchRelevant);
        test("search: operators in the query are plain words",           ContextTests::searchInjection);
        test("search: index rebuilt from an existing Journal.md",        ContextTests::indexRebuilt);
        test("summary: steward-only, size-capped, tracks what it covers", ContextTests::summaryCovers);
        test("sense: what the steward reads does not grow with the journal", ContextTests::boundedSense);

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

    static void searchRelevant() throws Exception {
        fresh();
        journal("tentativa", "Relatório semanal de criptomoedas: API da CoinGecko falhou por limite de taxa");
        journal("decisao", "Usar Java 21 com virtual threads no servidor do blog");
        journal("resultado", "Post sobre records publicado");
        journal("reflexao", "Cripto: trocar a fonte de cotações resolveu o limite");
        JsonNode r = ok(call("search", "steward", "{\"query\":\"relatorio cripto\"}"));
        String found = r.path("matches").toString();
        check(r.path("matches").size() == 2, "two crypto entries: " + found);
        check(found.contains("CoinGecko") && found.contains("fonte de cotações"), "both found: " + found);
        check(!found.contains("virtual threads") && !found.contains("records"), "nothing unrelated: " + found);
        check(ok(call("search", "steward", "{\"query\":\"kubernetes\"}")).path("matches").isEmpty(), "no match → empty");
    }

    static void searchInjection() throws Exception {
        fresh();
        journal("nota", "texto qualquer sobre java");
        for (String q : new String[]{"java\\\" OR *", "NEAR(java", "content:java", "-java", "\\\"\\\""}) {
            JsonNode reply = call("search", "steward", "{\"query\":\"" + q + "\"}");
            check(reply.path("type").asText().equals("capability.result") || error(reply).contains("query"),
                    "query " + q + " handled: " + reply);
        }
    }

    static void indexRebuilt() throws Exception {
        fresh();
        Files.createDirectories(ContextPlugin.mindDir);
        Files.writeString(ContextPlugin.mindDir.resolve("Journal.md"),
                "# Journal\n- [2026-11-01 10:00] decisao — Objetivo: blog sobre Java\n"
              + "- [2026-11-02 10:00] tentativa — Primeiro rascunho sobre\n  garbage collectors\n");
        JsonNode r = ok(call("search", "steward", "{\"query\":\"garbage\"}"));
        check(r.path("matches").size() == 1, "found in a journal written before the index: " + r);
        check(r.path("matches").get(0).path("content").asText().contains("rascunho sobre\ngarbage"),
                "multi-line entry kept: " + r);
        journal("resultado", "garbage collectors post publicado");
        check(ok(call("search", "steward", "{\"query\":\"garbage\"}")).path("matches").size() == 2, "new entry indexed");
    }

    static void summaryCovers() throws Exception {
        fresh();
        for (int i = 1; i <= 3; i++) journal("nota", "entrada " + i);
        check(ok(call("status", "steward", "{}")).path("journal").path("unsummarized").asInt() == 3, "3 unsummarized");
        check(error(call("save", "assistant", "{\"scope\":\"summary\",\"content\":\"x\"}")) != null, "assistant cannot write it");
        String tooLong = "x".repeat(ContextPlugin.summaryMaxChars + 1);
        check(error(call("save", "steward", "{\"scope\":\"summary\",\"content\":\"" + tooLong + "\"}")).contains("too long"),
                "size cap enforced");
        ok(call("save", "steward", "{\"scope\":\"summary\",\"content\":\"# Summary\\nTrês entradas.\"}"));
        check(ok(call("status", "steward", "{}")).path("journal").path("unsummarized").asInt() == 0, "all covered");
        journal("nota", "entrada 4");
        check(ok(call("status", "steward", "{}")).path("journal").path("unsummarized").asInt() == 1, "one new");
        check(ok(call("load", "steward", "{\"scope\":\"summary\"}")).path("content").asText().contains("Três entradas"),
                "summary loaded");
    }

    static void boundedSense() throws Exception {
        fresh();
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\\nBlog semanal sobre Java\"}"));
        ok(call("save", "steward", "{\"scope\":\"summary\",\"content\":\"" + "resumo ".repeat(400) + "\"}"));
        int small = 0;
        for (int i = 1; i <= 300; i++) {
            journal(i % 3 == 0 ? "tentativa" : "nota", "Entrada " + i + " sobre posts de Java, rascunhos e revisões do blog " + "detalhe ".repeat(20));
            if (i == 30) small = senseSize();
        }
        int large = senseSize();
        System.out.println("        sense payload: 30 entries → " + small + " chars, 300 entries → " + large + " chars");
        check(large <= small * 1.1, "sense stays the same size: " + small + " → " + large);
    }

    /** What the steward's SENSE step reads (persona.md): status, goal, summary, 5 entries, one search. */
    static int senseSize() throws Exception {
        return call("status", "steward", "{}").toString().length()
             + call("load", "steward", "{\"scope\":\"goal\"}").toString().length()
             + call("load", "steward", "{\"scope\":\"summary\"}").toString().length()
             + call("load", "steward", "{\"scope\":\"journal\",\"limit\":5}").toString().length()
             + call("search", "steward", "{\"query\":\"rascunhos Java\"}").toString().length();
    }

    static void journal(String kind, String text) throws Exception {
        ok(call("save", "steward", KernelEvent.MAPPER.writeValueAsString(
                Map.of("scope", "journal", "kind", kind, "content", text))));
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
