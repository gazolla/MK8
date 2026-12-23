///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../projects/t-kiwi/system/family-care/CarePlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.time.*;
import java.util.ArrayList;
import java.util.List;

/**
 * CareTests — family-care (docs/kiwi/family-f6-plano.md §3): medicines on time with "taken" and one
 * escalation, chores in turns with a scoreboard, dates ahead; who may remind whom (Reach, with a
 * person.list stand-in); without a stamp everything is the owner's. The clock is set by the test.
 * Run from the repository root: jbang tests/CareTests.java
 */
public class CareTests {

    static int passed = 0, failed = 0;
    static final ZoneId Z = ZoneId.systemDefault();
    static ZonedDateTime now;
    static ByteArrayOutputStream bus;

    public static void main(String[] args) {
        test("medicine: 💊 at its time with Visto; once; not before",             CareTests::medOnTime);
        test("medicine: not confirmed → ⚠️ once to the responsible; taken → none", CareTests::escalation);
        test("'tomei' by chat and by the Visto button",                          CareTests::taken);
        test("chores: turns pass on, Visto = done, scoreboard and 'não feita'",  CareTests::chores);
        test("dates: 7, 1 and 0 days ahead, with the age; each once",            CareTests::dates);
        test("reach: Ana cannot remind Pedro; her space she can",                CareTests::reach);
        test("each sees hers and her spaces'; remove only hers",                 CareTests::visibility);
        test("no stamp: everything is the owner's, notices with no 'to'",        CareTests::alone);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Harness ──────────────────────────────────────────────────────────────

    static final String ANA = "{\"id\":\"ana\",\"name\":\"Ana\",\"areas\":[\"ana\",\"familia\"]}";
    static final String PEDRO = "{\"id\":\"pedro\",\"name\":\"Pedro\",\"areas\":[\"pedro\",\"obra\"]}";
    static final String DONO = "{\"id\":\"dono\",\"name\":\"Gazolla\",\"areas\":[\"dono\",\"familia\",\"obra\"]}";

    static void fresh(LocalDateTime at) throws Exception {
        CarePlugin.file = Files.createTempDirectory("mk8care").resolve("family-care.json");
        now = at.atZone(Z);
        CarePlugin.clock = () -> now;
        bus = new ByteArrayOutputStream();
        CarePlugin.bus = bus;
        // person.list as the family answers it: Ana reaches the owner (familia); Pedro the owner (obra).
        Reach.personList = (session, x) -> {
            try {
                return KernelEvent.MAPPER.readTree(switch (session) {
                    case "tg-77" -> "{\"people\":[{\"id\":\"dono\",\"name\":\"Gazolla\"},{\"id\":\"ana\",\"name\":\"Ana\"}],\"spaces\":{\"familia\":[\"dono\",\"ana\"]}}";
                    case "tg-88" -> "{\"people\":[{\"id\":\"dono\",\"name\":\"Gazolla\"},{\"id\":\"pedro\",\"name\":\"Pedro\"}],\"spaces\":{\"obra\":[\"dono\",\"pedro\"]}}";
                    default -> "{\"people\":[{\"id\":\"dono\",\"name\":\"Gazolla\"},{\"id\":\"ana\",\"name\":\"Ana\"},{\"id\":\"pedro\",\"name\":\"Pedro\"}],"
                            + "\"spaces\":{\"familia\":[\"dono\",\"ana\"],\"obra\":[\"dono\",\"pedro\"]}}";
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        };
    }

    static String session(String who) {
        return who == null ? null : who.contains("\"ana\"") ? "tg-77" : who.contains("\"pedro\"") ? "tg-88" : "tg-42";
    }

    static Object call(String cap, String input, String who) throws Exception {
        String payload = "{\"input\":" + input + (who == null ? "" : ",\"principal\":" + who) + "}";
        return CarePlugin.run(cap, KernelEvent.MAPPER.readTree(payload), session(who));
    }

    static String error(String cap, String input, String who) {
        try { call(cap, input, who); } catch (Exception e) { return e.getMessage(); }
        throw new AssertionError(cap + " should fail");
    }

    static void at(int h, int m) { now = now.with(LocalTime.of(h, m)); }

    /** The owner.notify events published since the last call. */
    static List<JsonNode> notices() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        var in = new ByteArrayInputStream(bus.toByteArray());
        String f;
        while ((f = KernelEvent.readFrame(in)) != null) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().equals("owner.notify")) out.add(KernelEvent.MAPPER.readTree(e.path("payload").asText()));
        }
        bus.reset();
        return out;
    }

    // ── Tests ────────────────────────────────────────────────────────────────

    static void medOnTime() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 15, 7, 0));
        call("care.med.add", "{\"what\":\"Losartana 50 mg (vó)\",\"times\":[\"8:00\",\"20:00\"],\"to\":\"familia\"}", ANA);
        CarePlugin.tick();
        check(notices().isEmpty(), "nothing before 08:00");
        at(8, 0);
        CarePlugin.tick();
        List<JsonNode> n = notices();
        check(n.size() == 1 && n.get(0).path("text").asText().contains("Losartana") && n.get(0).path("to").asText().equals("familia")
                && n.get(0).path("ack").asText().startsWith("c-"), "💊 to the family, with a Visto: " + n);
        at(8, 5);
        CarePlugin.tick();
        check(notices().isEmpty(), "once");
        check(call("care.list", "{}", ANA).toString().contains("08:00 ⏳"), "open in the list");
    }

    static void escalation() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 15, 8, 0));
        call("care.med.add", "{\"what\":\"Insulina\",\"times\":[\"08:00\"],\"to\":\"familia\",\"escalate\":\"eu\",\"after\":30}", ANA);
        CarePlugin.tick();
        notices();
        at(8, 29);
        CarePlugin.tick();
        check(notices().isEmpty(), "not yet");
        at(8, 30);
        CarePlugin.tick();
        List<JsonNode> n = notices();
        check(n.size() == 1 && n.get(0).path("icon").asText().equals("⚠️") && n.get(0).path("to").asText().equals("ana"), "⚠️ to Ana: " + n);
        at(9, 0);
        CarePlugin.tick();
        check(notices().isEmpty(), "escalated once");
        // Another day, taken in time: no escalation.
        now = now.plusDays(1).with(LocalTime.of(8, 0));
        CarePlugin.tick();
        notices();
        call("care.done", "{}", ANA);
        at(9, 0);
        CarePlugin.tick();
        check(notices().isEmpty(), "taken: nobody is alarmed");
    }

    static void taken() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 15, 8, 0));
        call("care.med.add", "{\"what\":\"Vitamina\",\"times\":[\"08:00\",\"20:00\"]}", ANA);
        CarePlugin.tick();
        String ack = notices().get(0).path("ack").asText();
        check(CarePlugin.ack(ack), "the Visto button is ours");
        check(!CarePlugin.ack("ab12cd"), "a recado's id is not");
        check(call("care.list", "{}", ANA).toString().contains("08:00 ✅"), "taken by the button");
        at(20, 0);
        CarePlugin.tick();
        notices();
        check(call("care.done", "{}", ANA).toString().contains("Vitamina (20:00)"), "'tomei' marks the open one");
        check(error("care.done", "{}", ANA).contains("nothing of yours open"), "nothing left");
        check(error("care.done", "{}", PEDRO).contains("nothing of yours open"), "and Pedro never marks Ana's");
    }

    static void chores() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 14, 19, 0));               // a Monday
        call("care.chore.add", "{\"task\":\"lavar a louça\",\"people\":[\"Ana\",\"dono\"],\"every\":\"diario\",\"time\":\"20:00\"}", DONO);
        at(20, 0);
        CarePlugin.tick();
        List<JsonNode> n = notices();
        check(n.size() == 1 && n.get(0).path("to").asText().equals("ana") && n.get(0).path("text").asText().contains("sua vez"), "Ana's turn: " + n);
        check(call("care.done", "{}", ANA).toString().contains("ponto para ana"), "she did it");
        now = now.plusDays(1);
        CarePlugin.tick();
        n = notices();
        check(n.size() == 1 && n.get(0).path("to").asText().equals("dono"), "then the owner's: " + n);
        now = now.plusDays(1);                                    // the owner did not
        CarePlugin.tick();
        check(notices().get(0).path("to").asText().equals("ana"), "Ana again");
        String score = call("care.score", "{}", ANA).toString();
        check(score.contains("ana: 1") && score.contains("dono: 0 (1 não feita)"), "scoreboard: " + score);
        String id = CarePlugin.load().get("chores").get(0).path("id").asText();
        call("care.reset", "{\"id\":\"" + id + "\"}", DONO);
        check(call("care.score", "{}", DONO).toString().contains("ana: 0"), "reset");
    }

    static void dates() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 8, 10, 0));
        call("care.date.add", "{\"when\":\"1986-12-15\",\"what\":\"aniversário da Ana\",\"to\":\"familia\"}", DONO);
        CarePlugin.tick();
        List<JsonNode> n = notices();
        check(n.size() == 1 && n.get(0).path("text").asText().contains("Faltam 7 dias") && n.get(0).path("text").asText().contains("40 anos"), "7 days: " + n);
        CarePlugin.tick();
        check(notices().isEmpty(), "once");
        now = now.plusDays(6).with(LocalTime.of(8, 0));
        CarePlugin.tick();
        check(notices().isEmpty(), "not before the hour");
        at(9, 0);
        CarePlugin.tick();
        check(notices().get(0).path("text").asText().startsWith("Amanhã"), "1 day");
        now = now.plusDays(1);
        CarePlugin.tick();
        check(notices().get(0).path("text").asText().startsWith("Hoje"), "the day");
        check(call("care.list", "{\"kind\":\"date\"}", ANA).toString().contains("15/12"), "Ana sees it (familia)");
    }

    static void reach() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 15, 7, 0));
        check(error("care.med.add", "{\"what\":\"x\",\"times\":[\"08:00\"],\"to\":\"pedro\"}", ANA).contains("cannot reach"), "Ana → Pedro refused");
        check(error("care.med.add", "{\"what\":\"x\",\"times\":[\"08:00\"],\"to\":\"obra\"}", ANA).contains("cannot reach"), "nor a space not hers");
        check(error("care.chore.add", "{\"task\":\"x\",\"people\":[\"pedro\"],\"every\":\"diario\"}", ANA).contains("cannot reach"), "nor in a chore");
        call("care.med.add", "{\"what\":\"x\",\"times\":[\"08:00\"],\"to\":\"Gazolla\"}", ANA);       // by name, sharing familia
        check(CarePlugin.load().get("meds").get(0).path("to").asText().equals("dono"), "by name to the owner");
        check(error("care.med.add", "{\"what\":\"x\",\"times\":[\"08:00\"]}", "{\"id\":\"ana\",\"areas\":[\"familia\"],\"shared\":true}")
                .contains("private conversation"), "not set up from the group");
    }

    static void visibility() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 15, 7, 0));
        call("care.med.add", "{\"what\":\"Ana's own\",\"times\":[\"08:00\"]}", ANA);
        call("care.med.add", "{\"what\":\"Obra's\",\"times\":[\"08:00\"],\"to\":\"obra\"}", PEDRO);
        check(!call("care.list", "{}", ANA).toString().contains("Obra's"), "Ana does not see the obra's");
        check(!call("care.list", "{}", PEDRO).toString().contains("Ana's own"), "Pedro does not see Ana's");
        String id = CarePlugin.load().get("meds").get(0).path("id").asText();
        check(error("care.remove", "{\"id\":\"" + id + "\"}", PEDRO).contains("no item"), "nor removes it");
        check(call("care.remove", "{\"id\":\"" + id + "\"}", ANA).toString().contains("Removido"), "she does");
    }

    static void alone() throws Exception {
        fresh(LocalDateTime.of(2026, 12, 15, 8, 0));
        call("care.med.add", "{\"what\":\"Vitamina D\",\"times\":[\"08:00\"]}", null);
        check(error("care.med.add", "{\"what\":\"x\",\"times\":[\"08:00\"],\"to\":\"ana\"}", null).contains("only you"), "nobody else to reach");
        CarePlugin.tick();
        List<JsonNode> n = notices();
        check(n.size() == 1 && !n.get(0).has("to"), "to the owner (no 'to'): " + n);
        check(call("care.done", "{}", null).toString().contains("Vitamina D"), "'tomei'");
    }

    // ── Plumbing ─────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " — " + t); }
    }

    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}
