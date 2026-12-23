///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../projects/t-kiwi/system/family-decide/DecidePlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * DecideTests — family-decide (docs/kiwi/family-f6-plano.md §4): a secret santa where each one learns
 * only her own match (never the organizer, never a result), private polls with secret answers,
 * quick votes, closing on time or when everyone answered; only people she reaches take part.
 * Run from the repository root: jbang tests/DecideTests.java
 */
public class DecideTests {

    static int passed = 0, failed = 0;
    static Instant now;
    static ByteArrayOutputStream bus;

    public static void main(String[] args) {
        test("santa: a derangement, each told only her own, in private",       DecideTests::santa);
        test("santa: exclusions kept; impossible ones refused; mine only hers", DecideTests::santaRules);
        test("private poll: asked one by one; result has counts, no names",   DecideTests::privatePoll);
        test("answers: one per person, changeable; outsiders refused",         DecideTests::answers);
        test("everyone answered → closed and told; closing is the creator's", DecideTests::closing);
        test("quick vote: told to the space, closes on time",                  DecideTests::quick);
        test("only people she reaches; none without the house's people",       DecideTests::reach);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Harness ──────────────────────────────────────────────────────────────

    static final String DONO = "{\"id\":\"dono\",\"name\":\"Gazolla\",\"areas\":[\"dono\",\"familia\"]}";
    static final String ANA = "{\"id\":\"ana\",\"name\":\"Ana\",\"areas\":[\"ana\",\"familia\"]}";
    static final String PEDRO = "{\"id\":\"pedro\",\"name\":\"Pedro\",\"areas\":[\"pedro\",\"familia\"]}";
    static final String BIA = "{\"id\":\"bia\",\"name\":\"Bia\",\"areas\":[\"bia\",\"familia\"]}";
    static final String ZE = "{\"id\":\"ze\",\"name\":\"Zé\",\"areas\":[\"ze\"]}";
    static final List<String> FAMILY = List.of("dono", "ana", "pedro", "bia");

    static void fresh() throws Exception {
        DecidePlugin.file = Files.createTempDirectory("mk8decide").resolve("family-decide.json");
        now = Instant.parse("2026-12-15T12:00:00Z");
        DecidePlugin.clock = () -> now;
        DecidePlugin.random = new Random(7);
        bus = new ByteArrayOutputStream();
        DecidePlugin.bus = bus;
        // person.list: the family space has four; Zé (a guest) reaches nobody but himself.
        Reach.personList = (session, x) -> {
            try {
                return KernelEvent.MAPPER.readTree("ze".equals(session)
                        ? "{\"people\":[{\"id\":\"ze\",\"name\":\"Zé\"}],\"spaces\":{}}"
                        : "{\"people\":[{\"id\":\"dono\",\"name\":\"Gazolla\"},{\"id\":\"ana\",\"name\":\"Ana\"},{\"id\":\"pedro\",\"name\":\"Pedro\"},"
                        + "{\"id\":\"bia\",\"name\":\"Bia\"},{\"id\":\"ze\",\"name\":\"Zé\"}],\"spaces\":{\"familia\":[\"dono\",\"ana\",\"pedro\",\"bia\"]}}");
            } catch (Exception e) { throw new RuntimeException(e); }
        };
    }

    static Object call(String cap, String input, String who) throws Exception {
        String payload = "{\"input\":" + input + (who == null ? "" : ",\"principal\":" + who) + "}";
        String session = who == null ? null : KernelEvent.MAPPER.readTree(who).path("id").asText();
        return DecidePlugin.run(cap, KernelEvent.MAPPER.readTree(payload), session);
    }

    static String error(String cap, String input, String who) {
        try { call(cap, input, who); } catch (Exception e) { return e.getMessage(); }
        throw new AssertionError(cap + " should fail");
    }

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

    static String pollId() throws Exception {
        var polls = DecidePlugin.load().get("polls");
        return polls.get(polls.size() - 1).path("id").asText();
    }

    static final Map<String, String> NAMES = Map.of("dono", "Gazolla", "ana", "Ana", "pedro", "Pedro", "bia", "Bia");

    // ── Tests ────────────────────────────────────────────────────────────────

    static void santa() throws Exception {
        fresh();
        String reply = call("decide.santa.draw", "{\"name\":\"Natal\",\"space\":\"familia\",\"budget\":\"R$ 100\"}", DONO).toString();
        List<JsonNode> n = notices();
        check(n.size() == 4, "one private notice each: " + n.size());
        Set<String> to = new HashSet<>(), drawn = new HashSet<>();
        for (JsonNode x : n) {
            String person = x.path("to").asText();
            to.add(person);
            String text = x.path("text").asText();
            List<String> named = NAMES.entrySet().stream().filter(e -> text.contains("**" + e.getValue() + "**")).map(Map.Entry::getKey).toList();
            check(named.size() == 1 && !named.get(0).equals(person), person + " drew one other: " + text);
            check(text.contains("R$ 100"), "with the value");
            drawn.add(named.get(0));
        }
        check(to.equals(Set.copyOf(FAMILY)) && drawn.equals(Set.copyOf(FAMILY)), "everyone gives and receives once");
        for (String name : NAMES.values()) check(!reply.contains(name), "the organizer's reply names nobody: " + reply);
        check(!call("decide.list", "{}", DONO).toString().contains("**"), "nor the list");
    }

    static void santaRules() throws Exception {
        for (int i = 0; i < 20; i++) {
            fresh();
            DecidePlugin.random = new Random(i);
            call("decide.santa.draw", "{\"name\":\"Natal\",\"space\":\"familia\",\"exclude\":[\"ana+pedro\"]}", DONO);
            var pairs = DecidePlugin.load().get("draws").get(0).path("pairs");
            check(!pairs.path("ana").asText().equals("pedro") && !pairs.path("pedro").asText().equals("ana"), "ana and pedro never: " + pairs);
        }
        fresh();
        check(error("decide.santa.draw", "{\"name\":\"x\",\"people\":[\"ana\",\"pedro\"]}", DONO).contains("at least 3"), "3 or more");
        check(error("decide.santa.draw", "{\"name\":\"x\",\"people\":[\"dono\",\"ana\",\"pedro\"],\"exclude\":[\"ana+pedro\",\"dono+ana\"]}", DONO)
                .contains("no draw fits"), "impossible exclusions");
        call("decide.santa.draw", "{\"name\":\"Natal\",\"space\":\"familia\"}", DONO);
        String ana = DecidePlugin.load().get("draws").get(0).path("pairs").path("ana").asText();
        String mine = call("decide.santa.mine", "{}", ANA).toString();
        check(mine.contains(NAMES.get(ana)) && NAMES.values().stream().filter(mine::contains).count() == 1, "hers only: " + mine);
        check(error("decide.santa.mine", "{}", "{\"id\":\"ana\",\"areas\":[\"familia\"],\"shared\":true}").contains("private"), "not in the group");
        check(error("decide.santa.mine", "{}", ZE).contains("no secret santa"), "Zé is in none");
    }

    static void privatePoll() throws Exception {
        fresh();
        call("decide.poll.create", "{\"question\":\"Onde passar o Natal?\",\"options\":[\"praia\",\"serra\"],\"mode\":\"privada\",\"space\":\"familia\"}", DONO);
        List<JsonNode> n = notices();
        check(n.size() == 4 && n.stream().allMatch(x -> x.path("to").isTextual() && !x.path("to").asText().equals("familia")), "one by one: " + n);
        String id = pollId();
        call("decide.answer", "{\"poll\":\"" + id + "\",\"answer\":\"praia\"}", ANA);
        call("decide.answer", "{\"answer\":\"2\"}", PEDRO);                     // the only open one; by number
        String r = call("decide.result", "{\"poll\":\"" + id + "\"}", BIA).toString();
        check(r.contains("praia: 1") && r.contains("serra: 1") && r.contains("2 de 4"), "counts: " + r);
        check(r.contains("faltam: Gazolla, Bia") && !r.contains("Ana") && !r.contains("Pedro"), "who is missing, never who answered what: " + r);
        check(error("decide.answer", "{\"answer\":\"praia\"}", "{\"id\":\"bia\",\"areas\":[\"familia\"],\"shared\":true}").contains("private"), "private: not in the group");
    }

    static void answers() throws Exception {
        fresh();
        call("decide.poll.create", "{\"question\":\"Sugestões para o Natal?\",\"mode\":\"privada\",\"people\":[\"ana\",\"pedro\",\"bia\"]}", DONO);
        String id = pollId();
        check(call("decide.answer", "{\"answer\":\"amigo secreto\"}", ANA).toString().contains("registrada"), "recorded");
        check(call("decide.answer", "{\"answer\":\"ceia na casa da vó\"}", ANA).toString().contains("trocada"), "changed");
        check(DecidePlugin.load().get("polls").get(0).path("answers").size() == 1, "one per person");
        check(error("decide.answer", "{\"poll\":\"" + id + "\",\"answer\":\"x\"}", ZE).contains("no poll"), "Zé is not in it");
        check(error("decide.answer", "{\"poll\":\"" + id + "\",\"answer\":\"x\"}", DONO).contains("not in poll"), "the creator was not asked");
        String r = call("decide.result", "{\"poll\":\"" + id + "\"}", DONO).toString();
        check(r.contains("\"ceia na casa da vó\"") && !r.contains("amigo secreto"), "open answers, the latest: " + r);
    }

    static void closing() throws Exception {
        fresh();
        call("decide.poll.create", "{\"question\":\"Pizza?\",\"options\":[\"sim\",\"não\"],\"mode\":\"privada\",\"people\":[\"ana\",\"pedro\"]}", DONO);
        String id = pollId();
        notices();
        check(error("decide.close", "{\"poll\":\"" + id + "\"}", ANA).contains("only who created"), "Ana cannot close it");
        call("decide.answer", "{\"answer\":\"sim\"}", ANA);
        check(call("decide.answer", "{\"answer\":\"sim\"}", PEDRO).toString().contains("Encerrada"), "the last answer closes it");
        List<JsonNode> n = notices();
        check(n.size() == 1 && n.get(0).path("text").asText().contains("sim: 2"), "the result told: " + n);
        Set<String> to = new HashSet<>();
        n.get(0).path("to").forEach(x -> to.add(x.asText()));
        check(to.equals(Set.of("ana", "pedro", "dono")), "to its people and its creator: " + to);
        check(error("decide.answer", "{\"poll\":\"" + id + "\",\"answer\":\"não\"}", ANA).contains("closed"), "closed");
    }

    static void quick() throws Exception {
        fresh();
        call("decide.poll.create", "{\"question\":\"Pizza ou japonês?\",\"options\":[\"pizza\",\"japonês\"],\"mode\":\"rapida\",\"space\":\"familia\"}", ANA);
        List<JsonNode> n = notices();
        check(n.size() == 1 && n.get(0).path("to").asText().equals("familia"), "told to the space: " + n);
        call("decide.answer", "{\"answer\":\"japones\"}", PEDRO);                 // without the accent
        call("decide.answer", "{\"answer\":\"pizza\"}", "{\"id\":\"bia\",\"areas\":[\"familia\"],\"shared\":true}");   // from the group: fine
        now = now.plus(Duration.ofMinutes(59));
        DecidePlugin.tick();
        check(notices().isEmpty(), "still open");
        now = now.plus(Duration.ofMinutes(1));
        DecidePlugin.tick();
        n = notices();
        check(n.size() == 1 && n.get(0).path("to").asText().equals("familia") && n.get(0).path("text").asText().contains("japonês: 1"), "closed on time: " + n);
    }

    static void reach() throws Exception {
        fresh();
        check(error("decide.poll.create", "{\"question\":\"x\",\"mode\":\"privada\",\"people\":[\"ana\"]}", ZE).contains("cannot reach"), "Zé cannot ask Ana");
        check(error("decide.santa.draw", "{\"name\":\"x\",\"space\":\"familia\"}", ZE).contains("cannot reach"), "nor draw the family");
        check(error("decide.list", "{}", null).contains("house's people"), "no stamp: says what it needs");
        check(error("decide.poll.create", "{\"question\":\"x\",\"mode\":\"talvez\",\"space\":\"familia\"}", ANA).contains("privada or rapida"), "mode");
    }

    // ── Plumbing ─────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " — " + t); }
    }

    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}
