///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/t-kiwi/system/context/ContextPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
    static final Path PLUGIN_DIR = Path.of(System.getProperty("user.dir")).resolve("projects/t-kiwi/system/context");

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
        test("save: a whole file is only replaced with the version it was read at", ContextTests::versionGuard);
        test("goal: only the owner side flips the Status switch",       ContextTests::statusGuard);
        test("journal: an entry with a ref is recorded once per kind",   ContextTests::journalRef);
        test("goal: the template is a work contract; its header lines keep the switch", ContextTests::goalContract);
        test("soul: a newer template is flagged until the owner re-ratifies", ContextTests::soulTemplateNewer);
        test("goal: status reports the next cycle; empty or invalid = none", ContextTests::nextCycle);
        test("goal: concluido is a switch state; the goal is no longer active", ContextTests::concluded);
        test("archive: a concluded goal moves out; journal and index stay",  ContextTests::archiveGoal);
        test("goals: several at once, each named by its Pasta",             ContextTests::severalGoals);
        test("goals: journal entries carry their goal; load/search filter",  ContextTests::journalPerGoal);
        test("goals: the old Goal.md/Summary.md become the first goal",      ContextTests::migratesOldGoal);
        test("goals: an index from before the goal column is rebuilt",       ContextTests::oldIndexRebuilt);
        test("lessons: in mind/, everyone reads, two writers, one line each", ContextTests::lessons);
        test("lessons: about a task, only the lessons that share a word",   ContextTests::lessonsAbout);
        test("lessons: a gap comes back for a similar request, not for its marker", ContextTests::lessonsGap);
        test("lessons: counted per theme, replaced, recurring once at the configured number", ContextTests::lessonsCounted);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    static void goalContract() throws Exception {
        fresh();
        JsonNode r = ok(call("load", "steward", "{\"scope\":\"goal\"}"));
        String t = r.path("content").asText();
        for (String part : List.of("Status:", "Pasta:", "Prazo:", "Ritmo:", "## Entregáveis", "## Vigiar", "## Marcos", "## Estado atual"))
            check(t.contains(part), "template has " + part);
        ok(call("save", "steward", "{\"scope\":\"goal\",\"statusChange\":true,\"content\":"
                + "\"# Goal\\nStatus: ativo\\nPasta: viagem-2027\\nPrazo: 2027-06-30\\nRitmo: diário\\n## Marcos\\n- [ ] 2027-03-01 comprar\"}"));
        JsonNode s = ok(call("status", "steward", "{}"));
        check(s.path("goal").path("active").asBoolean(), "header lines do not hide the Status switch: " + s);
    }

    static void nextCycle() throws Exception {
        check(ContextPlugin.nextCycle("Status: ativo\nPróximo ciclo: 2026-12-03T08:00\n").toString().equals("2026-12-03T08:00"), "ISO");
        check(ContextPlugin.nextCycle("proximo ciclo: 2026-12-03 08:00").toString().equals("2026-12-03T08:00"), "space, no accent");
        check(ContextPlugin.nextCycle("Next cycle: 2026-12-03T08:00").toString().equals("2026-12-03T08:00"), "English");
        check(ContextPlugin.nextCycle("Próximo ciclo:\n") == null, "empty");
        check(ContextPlugin.nextCycle("Próximo ciclo: amanhã") == null, "invalid");
        check(ContextPlugin.nextCycle("Status: ativo") == null, "absent");
        fresh();
        check(ok(call("load", "steward", "{\"scope\":\"goal\"}")).path("content").asText().contains("Próximo ciclo:"), "template has the line");
        ok(call("save", "steward", "{\"scope\":\"goal\",\"statusChange\":true,\"content\":"
                + "\"# Goal\\nStatus: ativo\\nRitmo: diário\\nPróximo ciclo: 2026-12-04T08:00\"}"));
        JsonNode g = ok(call("status", "steward", "{}")).path("goal");
        check(g.path("active").asBoolean() && g.path("nextCycle").asText().equals("2026-12-04T08:00"), "status: " + g);
    }

    static void soulTemplateNewer() throws Exception {
        fresh();
        int current = ContextPlugin.soulTemplateVersion(ContextPlugin.template("soul"));
        check(current >= 2, "the template carries its version: " + current);
        // A Soul ratified before versions existed (no mark) is version 1.
        Files.createDirectories(ContextPlugin.mindDir);
        Files.writeString(ContextPlugin.mindDir.resolve("Soul.md"), ContextPlugin.RATIFIED_MARK + "2026-01-01 -->\n# Soul\n");
        JsonNode soul = ok(call("status", "assistant", "{}")).path("soul");
        check(soul.path("templateNewer").asBoolean(), "older ratified Soul flagged: " + soul);
        check(soul.path("version").asInt() == 1, "an unmarked Soul is version 1: " + soul);
        JsonNode t = ok(call("load", "assistant", "{\"scope\":\"soul\",\"template\":true}"));
        check(t.path("template").asBoolean() && t.path("content").asText().contains("avisos curtos"), "template returned for review");
        ok(call("save", "assistant", "{\"scope\":\"soul\",\"ratified\":true,\"version\":\""
                + ok(call("load", "assistant", "{\"scope\":\"soul\"}")).path("version").asText()
                + "\",\"content\":\"<!-- soul-template: 1 -->\\n# Soul\\nnova regra\"}"));
        String saved = Files.readString(ContextPlugin.mindDir.resolve("Soul.md"));
        check(saved.contains("<!-- soul-template: " + current + " -->") && !saved.contains("soul-template: 1"),
                "re-ratified Soul stamped with the current version: " + saved);
        JsonNode after = ok(call("status", "assistant", "{}")).path("soul");
        check(!after.path("templateNewer").asBoolean(), "no longer flagged");
        check(after.path("version").asInt() == current, "status says which version was ratified: " + after);
    }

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
        check(!ok(call("status", "steward", "{}")).path("goal").path("active").asBoolean(), "no goal → not active");
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: sem objetivo ativo\"}"));
        check(!ok(call("status", "steward", "{}")).path("goal").path("active").asBoolean(), "template status → not active");
        ok(call("save", "steward", "{\"scope\":\"goal\",\"statusChange\":true,\"content\":\"# Goal\\nStatus: ativo\"}"));
        check(Files.readString(goalFile()).contains("ativo"), "steward wrote goal");
        check(ok(call("status", "steward", "{}")).path("goal").path("active").asBoolean(), "Status: ativo → active");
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
        check(error(call("save", "steward", "{\"scope\":\"summary\",\"content\":\"sem objetivo\"}")).contains("belongs to a goal"),
                "a summary needs a goal");
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\\nPasta: blog\"}"));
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

    static void versionGuard() throws Exception {
        fresh();
        JsonNode first = ok(call("load", "assistant", "{\"scope\":\"user\"}"));
        check(first.path("version").asText().equals("new"), "a missing file has version new: " + first);
        ok(raw("save", "assistant", "{\"scope\":\"user\",\"version\":\"new\",\"content\":\"# User\\n- Idioma: pt\"}"));
        String v1 = ok(call("load", "assistant", "{\"scope\":\"user\"}")).path("version").asText();
        check(!v1.equals("new"), "a saved file has a content version");
        check(error(raw("save", "assistant", "{\"scope\":\"user\",\"content\":\"# User\"}")).contains("version"),
                "a save without version is refused");
        Files.writeString(ContextPlugin.mindDir.resolve("User.md"), "# User\n- Idioma: pt\n- Editado pelo dono\n");
        String why = error(raw("save", "assistant", "{\"scope\":\"user\",\"version\":\"" + v1 + "\",\"content\":\"# User\\n- Idioma: en\"}"));
        check(why != null && why.contains("changed since you loaded it"), "a stale version is refused: " + why);
        check(Files.readString(ContextPlugin.mindDir.resolve("User.md")).contains("Editado pelo dono"), "the owner's edit survives");
        String v2 = ok(call("load", "assistant", "{\"scope\":\"user\"}")).path("version").asText();
        ok(raw("save", "assistant", "{\"scope\":\"user\",\"version\":\"" + v2 + "\",\"content\":\"# User\\n- Idioma: pt\\n- Editado pelo dono\\n- Estilo: curto\"}"));
        check(Files.readString(ContextPlugin.mindDir.resolve("User.md")).contains("Estilo: curto"), "a fresh version is accepted");
    }

    static void statusGuard() throws Exception {
        fresh();
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: pausado\\n## Estado atual\\ninício\"}"));
        for (String flag : new String[]{"", "\"statusChange\":true,"}) {      // no flag can open the switch
            String why = error(call("save", "steward", "{\"scope\":\"goal\"," + flag + "\"content\":\"# Goal\\nStatus: ativo\\n## Estado atual\\ninício\"}"));
            check(why != null && why.contains("pausado"), "the steward cannot flip the switch (" + flag + "): " + why);
        }
        check(!ok(call("status", "steward", "{}")).path("goal").path("active").asBoolean(), "still paused");
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: pausado\\n## Estado atual\\npost 1 publicado\"}"));
        check(Files.readString(goalFile()).contains("post 1 publicado"), "other sections change freely");
        check(error(call("goal.status", "steward", "{\"status\":\"ativo\"}")).contains("assistant"), "the steward cannot resume itself");
        check(ok(call("goal.status", "assistant", "{\"status\":\"ativo\"}")).asText().contains("ativo"), "the assistant resumes it");
        check(ok(call("status", "steward", "{}")).path("goal").path("active").asBoolean(), "active again");
        check(Files.readString(goalFile()).contains("post 1 publicado"), "only the Status line changed");
        check(error(call("goal.status", "assistant", "{\"status\":\"apagado\"}")) != null, "unknown status refused");
    }

    static void concluded() throws Exception {
        fresh();
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\\nPasta: viagem\"}"));
        check(error(call("goal.status", "steward", "{\"status\":\"concluido\"}")) != null, "the steward cannot close itself");
        ok(call("goal.status", "assistant", "{\"status\":\"concluido\"}"));
        JsonNode g = ok(call("status", "steward", "{}")).path("goal");
        check(!g.path("active").asBoolean() && g.path("status").asText().equals("concluido"), "concluded, not active: " + g);
        String why = error(call("save", "steward", "{\"scope\":\"goal\",\"version\":\"" + version("goal") + "\",\"content\":\"# Goal\\nStatus: ativo\\nPasta: viagem\"}"));
        check(why != null && why.contains("concluido"), "a save cannot reopen it: " + why);
    }

    static void archiveGoal() throws Exception {
        fresh();
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\\nPasta: Viagem Lisboa\"}"));
        journal("reflexao", "aprendizado: comprar passagens com 60 dias de antecedência");
        ok(call("save", "steward", "{\"scope\":\"summary\",\"version\":\"new\",\"content\":\"resumo da viagem\"}"));
        check(error(call("goal.archive", "steward", "{}")).contains("concluido"), "an active goal is not archived");
        ok(call("goal.status", "assistant", "{\"status\":\"concluido\"}"));
        check(error(call("goal.archive", "assistant", "{}")) != null, "only the goal's writer archives");
        JsonNode a = ok(call("goal.archive", "steward", "{}"));
        String where = a.path("archived").asText();
        check(where.matches("arquivo/\\d{4}-\\d{2}-\\d{2}-viagem-lisboa") && a.path("files").size() == 2, "archived: " + a);
        Path dir = ContextPlugin.mindDir.resolve(where);
        check(Files.readString(dir.resolve("Goal.md")).contains("Viagem Lisboa") && Files.readString(dir.resolve("Summary.md")).contains("resumo"),
                "both files moved");
        check(ContextPlugin.goals().isEmpty(), "no goal now");
        check(ok(call("load", "steward", "{\"scope\":\"goal\"}")).path("template").asBoolean(), "the next goal starts from the template");
        JsonNode st = ok(call("status", "steward", "{}"));
        check(st.path("journal").path("entries").asInt() == 1 && st.path("goals").size() == 0, "journal intact, no goals: " + st);
        check(ok(call("load", "steward", "{\"scope\":\"summary\"}")).path("template").asBoolean(), "the next goal's summary starts empty");
        check(ok(call("search", "steward", "{\"query\":\"passagens antecedencia\"}")).path("matches").size() == 1, "the learning is still found");
        JsonNode byKind = ok(call("search", "steward", "{\"query\":\"maquina cafe graos\",\"kind\":\"reflexao\"}")).path("matches");
        check(byKind.size() == 1 && byKind.get(0).path("content").asText().contains("antecedência"),
                "kind=reflexao finds the learning even with none of its words: " + byKind);
        check(ok(call("search", "steward", "{\"kind\":\"decisao\"}")).path("matches").size() == 0, "kind alone: none of that kind, none returned");
        check(error(call("search", "steward", "{}")) != null, "query or kind required");
        check(error(call("goal.archive", "steward", "{}")) != null, "nothing left to archive");
        // A second goal with the same folder on the same day does not overwrite the first archive.
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\\nPasta: Viagem Lisboa\"}"));
        ok(call("goal.status", "assistant", "{\"status\":\"concluido\"}"));
        check(ok(call("goal.archive", "steward", "{}")).path("archived").asText().equals(where + "-2"), "same day, same folder: -2");
    }

    static String goal(String pasta, String status) {
        return "{\"scope\":\"goal\",\"pasta\":\"" + pasta + "\",\"content\":\"# Goal\\nStatus: " + status + "\\nPasta: " + pasta + "\"}";
    }

    static void severalGoals() throws Exception {
        fresh();
        ok(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\\nPasta: Viagem Lisboa\"}"));
        check(ContextPlugin.goals().equals(List.of("viagem-lisboa")), "the first goal is named by its Pasta: " + ContextPlugin.goals());
        String why = error(call("save", "steward", "{\"scope\":\"goal\",\"content\":\"# Goal\\nStatus: ativo\\nPasta: blog\"}"));
        check(why != null && why.contains("pasta=blog"), "a second goal needs its pasta (never overwrites the first): " + why);
        ok(call("save", "steward", goal("blog", "ativo")));
        check(ContextPlugin.goals().equals(List.of("blog", "viagem-lisboa")), "two goals: " + ContextPlugin.goals());
        check(error(call("load", "steward", "{\"scope\":\"goal\"}")).contains("several goals"), "without pasta: refused, naming them");
        check(ok(call("load", "steward", "{\"scope\":\"goal\",\"pasta\":\"blog\"}")).path("content").asText().contains("Pasta: blog"), "load by pasta");
        check(ok(call("load", "steward", "{\"scope\":\"goal\",\"pasta\":\"novo\"}")).path("template").asBoolean(), "an unknown pasta: the template");
        ok(call("goal.status", "assistant", "{\"status\":\"pausado\",\"pasta\":\"blog\"}"));
        check(error(call("goal.status", "assistant", "{\"status\":\"ativo\"}")) != null, "the switch without pasta: refused");
        JsonNode st = ok(call("status", "steward", "{}"));
        check(st.path("goal").path("several").asInt() == 2 && st.path("goal").path("active").asBoolean(), "goal: several, one active: " + st.path("goal"));
        JsonNode goals = st.path("goals");
        check(goals.size() == 2 && goals.get(0).path("pasta").asText().equals("blog") && !goals.get(0).path("active").asBoolean()
                && goals.get(1).path("active").asBoolean(), "goals listed with their switch: " + goals);
        why = error(call("save", "steward", "{\"scope\":\"goal\",\"pasta\":\"blog\",\"content\":\"# Goal\\nStatus: pausado\\nPasta: outro\"}"));
        check(why != null && why.contains("never changes"), "a goal is never renamed: " + why);
        ok(call("save", "steward", "{\"scope\":\"summary\",\"pasta\":\"blog\",\"content\":\"resumo do blog\"}"));
        check(ok(call("load", "steward", "{\"scope\":\"summary\",\"pasta\":\"viagem-lisboa\"}")).path("template").asBoolean(), "summaries are per goal");
        ok(call("goal.status", "assistant", "{\"status\":\"concluido\",\"pasta\":\"blog\"}"));
        check(ok(call("goal.archive", "steward", "{\"pasta\":\"blog\"}")).path("archived").asText().endsWith("-blog"), "archive one goal");
        check(ContextPlugin.goals().equals(List.of("viagem-lisboa")), "the other goal stays: " + ContextPlugin.goals());
        check(ok(call("load", "steward", "{\"scope\":\"goal\"}")).path("pasta").asText().equals("viagem-lisboa"), "one goal again: no pasta needed");
    }

    static void journalPerGoal() throws Exception {
        fresh();
        ok(call("save", "steward", goal("blog", "ativo")));
        journal("resultado", "post 1 publicado");                       // the only goal: tagged with it
        ok(call("save", "steward", goal("viagem", "ativo")));
        journal("nota", "nota geral");                                  // several, none named: untagged
        ok(call("save", "steward", "{\"scope\":\"journal\",\"kind\":\"resultado\",\"pasta\":\"viagem\",\"content\":\"passagem achada\"}"));
        check(error(call("save", "steward", "{\"scope\":\"journal\",\"pasta\":\"nada\",\"content\":\"x\"}")).contains("no goal"), "unknown goal refused");
        String j = Files.readString(ContextPlugin.mindDir.resolve("Journal.md"));
        check(j.contains("resultado @blog — post 1") && j.contains("nota — nota geral") && j.contains("resultado @viagem — passagem"),
                "entries carry their goal: " + j);
        JsonNode l = ok(call("load", "steward", "{\"scope\":\"journal\",\"pasta\":\"viagem\"}"));
        check(l.path("totalEntries").asInt() == 1 && l.path("content").asText().contains("passagem"), "load keeps one goal: " + l);
        JsonNode m = ok(call("search", "steward", "{\"query\":\"post passagem\",\"pasta\":\"blog\"}")).path("matches");
        check(m.size() == 1 && m.get(0).path("pasta").asText().equals("blog"), "search keeps one goal: " + m);
        check(ok(call("search", "steward", "{\"pasta\":\"viagem\"}")).path("matches").size() == 1, "pasta alone: that goal's latest");
        JsonNode goals = ok(call("status", "steward", "{}")).path("goals");
        check(goals.get(0).path("unsummarized").asInt() == 1 && goals.get(1).path("unsummarized").asInt() == 1, "unsummarized per goal: " + goals);
        ok(call("save", "steward", "{\"scope\":\"summary\",\"pasta\":\"viagem\",\"content\":\"resumo\"}"));
        goals = ok(call("status", "steward", "{}")).path("goals");
        check(goals.get(1).path("unsummarized").asInt() == 0 && goals.get(0).path("unsummarized").asInt() == 1, "a summary covers its own goal: " + goals);
    }

    static void migratesOldGoal() throws Exception {
        fresh();
        Files.createDirectories(ContextPlugin.mindDir);
        Files.writeString(ContextPlugin.mindDir.resolve("Goal.md"), "# Goal\nStatus: ativo\nPasta: Café em grãos\n");
        Files.writeString(ContextPlugin.mindDir.resolve("Summary.md"), "<!-- covers: 0 entries -->\nresumo antigo\n");
        JsonNode st = ok(call("status", "steward", "{}"));
        check(st.path("goal").path("pasta").asText().equals("cafe-em-graos") && st.path("goal").path("active").asBoolean(), "migrated: " + st.path("goal"));
        check(!Files.exists(ContextPlugin.mindDir.resolve("Goal.md")) && Files.exists(ContextPlugin.mindDir.resolve("goals/cafe-em-graos.md"))
                && Files.readString(ContextPlugin.mindDir.resolve("summaries/cafe-em-graos.md")).contains("resumo antigo"), "files moved");
        Files.writeString(ContextPlugin.mindDir.resolve("Summary.md"), "Objetivo anterior arquivado em arquivo/x/.\n");
        ok(call("status", "steward", "{}"));
        check(!Files.exists(ContextPlugin.mindDir.resolve("Summary.md")), "a summary without a goal goes to the archive");
        try (var l = Files.list(ContextPlugin.mindDir.resolve("arquivo"))) { check(l.count() == 1, "kept in arquivo/"); }
    }

    static void oldIndexRebuilt() throws Exception {
        fresh();
        Files.createDirectories(ContextPlugin.mindDir);
        Files.writeString(ContextPlugin.mindDir.resolve("Journal.md"), "# Journal\n- [2026-12-01 09:00] reflexao — aprendizado antigo\n");
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + ContextPlugin.mindDir.resolve("memory.db"));
             var st = c.createStatement()) {
            st.execute("CREATE VIRTUAL TABLE memory USING fts5(ts UNINDEXED, kind, content, tokenize = 'unicode61 remove_diacritics 2')");
            st.execute("INSERT INTO memory(ts, kind, content) VALUES ('2026-12-01 09:00','reflexao','aprendizado antigo')");
        }
        check(ok(call("search", "steward", "{\"query\":\"aprendizado\"}")).path("matches").size() == 1, "the old index is rebuilt and still finds it");
    }

    /** The only goal's file (mind/goals/<Pasta>.md). */
    static Path goalFile() throws Exception {
        return ContextPlugin.file("goal", ContextPlugin.goals().get(0));
    }

    static String version(String scope) throws Exception {
        return ok(call("load", "steward", "{\"scope\":\"" + scope + "\"}")).path("version").asText();
    }

    static void lessons() throws Exception {
        fresh();
        JsonNode r = ok(call("load", "planner", "{\"scope\":\"lessons\"}"));
        check(r.path("template").asBoolean(), "no lessons yet: the template");
        ok(call("save", "troubleshooter", "{\"scope\":\"lessons\",\"content\":\"svg: no PNG tool → write an SVG\"}"));
        ok(call("save", "creator", "{\"scope\":\"lessons\",\"content\":\"- rss:  feed timed out → retry later\"}"));
        String again = ok(call("save", "creator", "{\"scope\":\"lessons\",\"content\":\"SVG: no PNG  tool → write an SVG\"}")).asText();
        check(again.contains("already recorded"), "the same lesson is kept once: " + again);
        String why = error(call("save", "writer", "{\"scope\":\"lessons\",\"content\":\"x: y → z\"}"));
        check(why != null && why.contains("troubleshooter"), "only the creator and the troubleshooter write lessons: " + why);
        String t = ok(call("load", "writer", "{\"scope\":\"lessons\"}")).path("content").asText();
        check(t.startsWith("# Lessons") && t.contains("\n- svg: no PNG tool → write an SVG\n") && t.contains("\n- rss: feed timed out → retry later\n")
                && t.split("svg:", -1).length == 2, "everyone reads every lesson, one line each: " + t);
        check(Files.exists(ContextPlugin.mindDir.resolve("Lessons.md")), "kept in mind/, not the workspace");
    }

    static void lessonsAbout() throws Exception {
        fresh();
        check(ok(call("load", "writer", "{\"scope\":\"lessons\",\"about\":\"um gráfico\"}")).path("content").asText().isEmpty(),
                "no lessons yet: empty, not the template");
        for (String l : List.of("gráficos: nenhuma tool cria PNG → escrever um SVG",
                "rss-news-tool: feed hnrss.org timed out → retry later", "telegram: pengrad sem sendRichMessage → parse_mode HTML"))
            ok(call("save", "troubleshooter", KernelEvent.MAPPER.writeValueAsString(Map.of("scope", "lessons", "content", l))));
        String g = ok(call("load", "assistant", "{\"scope\":\"lessons\",\"about\":\"Faça um gráfico da cotação\"}")).path("content").asText();
        check(g.equals("- gráficos: nenhuma tool cria PNG → escrever um SVG"), "only the matching lesson (accents, plural): " + g);
        String t = ok(call("load", "creator", "{\"scope\":\"lessons\",\"about\":\"plugin do Telegram com HTML\"}")).path("content").asText();
        check(t.startsWith("- telegram:") && !t.contains("rss"), "telegram lesson only: " + t);
        check(ok(call("load", "writer", "{\"scope\":\"lessons\",\"about\":\"Escreva um poema para mim\"}")).path("content").asText().isEmpty(),
                "an unrelated task gets nothing");
        check(ok(call("load", "writer", "{\"scope\":\"lessons\",\"about\":\"Escrever um artigo sobre IA\"}")).path("content").asText().isEmpty(),
                "one shared word outside the theme is not enough");
        check(ok(call("load", "writer", "{\"scope\":\"lessons\"}")).path("content").asText().contains("rss-news-tool"), "without about: every lesson");
    }

    /**
     * Counted lessons: one line per theme, replaced and counted on each save; recurring once, at the
     * number the plugin.json configures (read from it, never written here).
     */
    static void lessonsCounted() throws Exception {
        fresh();
        JsonNode cfg = KernelEvent.MAPPER.readTree(PLUGIN_DIR.resolve("plugin.json").toFile()).path("context");
        check(cfg.has("lessonsRecurringAfter"), "the threshold is configured in plugin.json, not only a default in code");
        int after = ContextPlugin.lessonsRecurringAfter;
        check(after == cfg.path("lessonsRecurringAfter").asInt(), "the plugin uses the configured threshold: " + after);
        String[] themes = {"gap converter moedas", "Gap  Converter Moédas", "GAP converter moedas"};   // accents, case, spacing aside
        int recurred = 0;
        for (int i = 1; i <= after + 1; i++) {
            String content = themes[i % themes.length] + ": no capability for it → way " + i + (i > 1 ? " (×" + (i - 1) + ")" : "");
            JsonNode r = ok(call("save", "troubleshooter", KernelEvent.MAPPER.writeValueAsString(
                    Map.of("scope", "lessons", "counted", true, "content", content))));
            check(r.path("seen").asInt() == i, "save " + i + " is seen " + i + ": " + r);
            if (r.path("recurring").asBoolean()) { recurred++; check(i == after, "recurring only at " + after + ", not " + i); }
        }
        check(recurred == 1, "recurring is said exactly once: " + recurred);
        String all = ok(call("load", "writer", "{\"scope\":\"lessons\"}")).path("content").asText();
        List<String> lines = all.lines().filter(l -> l.toLowerCase(java.util.Locale.ROOT).contains("converter")).toList();
        check(lines.size() == 1, "one line for the theme: " + lines);
        check(lines.get(0).endsWith("way " + (after + 1) + " (×" + (after + 1) + ", " + java.time.LocalDate.now() + ")"),
                "the newest way, its count and the day once: " + lines.get(0));
        ContextPlugin.today = () -> java.time.LocalDate.now().plusDays(3);
        JsonNode later = ok(call("save", "troubleshooter", KernelEvent.MAPPER.writeValueAsString(
                Map.of("scope", "lessons", "counted", true, "content", "gap converter moedas: still none"))));
        ContextPlugin.today = java.time.LocalDate::now;
        check(later.path("lastSeen").asText().equals(java.time.LocalDate.now().toString()) && later.path("seen").asInt() == after + 2,
                "the previous time is told: " + later);
        Path lessonsFile = ContextPlugin.file("lessons");                                       // a line from before the date was kept
        Files.writeString(lessonsFile, Files.readString(lessonsFile) + "- route velha: an old way (×2)\n");
        JsonNode old = ok(call("save", "troubleshooter", "{\"scope\":\"lessons\",\"counted\":true,\"content\":\"route velha: newer way\"}"));
        check(old.path("seen").asInt() == 3 && !old.has("lastSeen"), "an old (×N) line is counted on, no date to tell: " + old);
        check(!ok(call("load", "assistant", "{\"scope\":\"lessons\",\"about\":\"converter moedas hoje\"}")).path("content").asText().isEmpty(),
                "a counted lesson still comes back in a briefing");
        String plain = ok(call("save", "troubleshooter", "{\"scope\":\"lessons\",\"content\":\"svg: no PNG → SVG\"}")).asText();
        check(plain.equals("lessons saved"), "without counted, as before: " + plain);
        check(error(call("save", "troubleshooter", "{\"scope\":\"lessons\",\"counted\":true,\"content\":\"no theme here\"}")) != null,
                "a counted lesson needs a theme");
    }

    /** A gap lesson: its theme is the need, so a similar request finds it; the marker alone finds nothing. */
    static void lessonsGap() throws Exception {
        fresh();
        String gap = "gap gráfico cotação cripto: no capability for it → agent.research (fechamentos diários, fonte) → tool.render (kind vega-lite)";
        ok(call("save", "troubleshooter", KernelEvent.MAPPER.writeValueAsString(Map.of("scope", "lessons", "content", gap))));
        ok(call("save", "troubleshooter", KernelEvent.MAPPER.writeValueAsString(Map.of("scope", "lessons",
                "content", "gap frete encomenda: no capability for it → agent.research (código de rastreio)"))));
        String similar = ok(call("load", "assistant", "{\"scope\":\"lessons\",\"about\":\"Quero os gráficos da cotação do ether\"}")).path("content").asText();
        check(similar.equals("- " + gap), "a similar request finds the gap, and only it: " + similar);
        check(ok(call("load", "assistant", "{\"scope\":\"lessons\",\"about\":\"mind the gap no metrô\"}")).path("content").asText().isEmpty(),
                "the marker alone pulls nothing");
        check(ok(call("load", "writer", "{\"scope\":\"lessons\",\"about\":\"Escreva um poema\"}")).path("content").asText().isEmpty(),
                "an unrelated request gets nothing");
    }

    static void journalRef() throws Exception {
        fresh();
        ok(call("save", "steward", "{\"scope\":\"journal\",\"kind\":\"resultado\",\"ref\":\"wf-1\",\"content\":\"workflow wf-1: achado A\"}"));
        String again = ok(call("save", "steward", "{\"scope\":\"journal\",\"kind\":\"resultado\",\"ref\":\"wf-1\",\"content\":\"achado A outra vez\"}")).asText();
        check(again.contains("already recorded"), "duplicate answered as already recorded: " + again);
        ok(call("save", "steward", "{\"scope\":\"journal\",\"kind\":\"tentativa\",\"ref\":\"wf-2\",\"content\":\"pesquisa X\"}"));
        ok(call("save", "steward", "{\"scope\":\"journal\",\"kind\":\"resultado\",\"ref\":\"wf-2\",\"content\":\"achado B\"}"));
        check(ok(call("status", "steward", "{}")).path("journal").path("entries").asInt() == 3, "3 entries, not 4");
        check(ok(call("search", "steward", "{\"query\":\"wf-2\"}")).path("matches").size() == 2,
                "the ref is added to the text, so it is searchable");
    }

    static void journal(String kind, String text) throws Exception {
        ok(call("save", "steward", KernelEvent.MAPPER.writeValueAsString(
                Map.of("scope", "journal", "kind", kind, "content", text))));
    }

    // ── Driving the plugin ────────────────────────────────────────────────────

    static void fresh() throws Exception {
        ContextPlugin.mindDir = Files.createTempDirectory("mk8mind").resolve("mind");
    }

    /**
     * Invokes context.{op} as {@code caller}; returns the single published reply. A whole-file save
     * without a version gets the file's current one, as an agent does after context_load (the
     * version rule itself is tested with {@link #raw}).
     */
    static JsonNode call(String op, String caller, String input) throws Exception {
        if (op.equals("save")) {
            var n = (com.fasterxml.jackson.databind.node.ObjectNode) KernelEvent.MAPPER.readTree(input);
            String scope = n.path("scope").asText();
            if (!n.has("version") && ContextPlugin.SCOPES.contains(scope) && !scope.equals("journal") && !scope.equals("lessons")) {
                // As an agent does: the version context_load returns for that file (goal/summary: that goal).
                var load = KernelEvent.MAPPER.createObjectNode().put("scope", scope);
                if (n.has("pasta")) load.put("pasta", n.get("pasta").asText());
                JsonNode l = raw("load", caller, load.toString());
                n.put("version", l.path("type").asText().equals("capability.result")
                        ? KernelEvent.MAPPER.readTree(l.path("payload").asText()).path("result").path("version").asText("new") : "new");
            }
            input = n.toString();
        }
        return raw(op, caller, input);
    }

    /** Invokes context.{op} exactly as given. */
    static JsonNode raw(String op, String caller, String input) throws Exception {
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
