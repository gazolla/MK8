///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/system/plugin-installer/PluginInstallerTool.java
//SOURCES ../projects/t-kiwi/system/gmail-watch/GmailWatchPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

/**
 * GmailWatchTests — system/gmail-watch, without Gmail:
 *   1. decisions: the notify query, people only, ids already announced, quiet hours (across
 *      midnight) and a mute — and how a mute is given (minutes, a time, off);
 *   2. announcing: one alert per message, a catch-up after downtime as a few alerts plus one
 *      summary, never twice (also after a restart: the state file), a failed send held for the
 *      next flush, held alerts summarized once the silence ends;
 *   3. the chat settings (validated, kept, reset) and the plugin.json contract;
 *   4. the installer's gate on an isolated kernel (no vault: it answers status, waiting).
 *
 * Run from the repository root:   jbang tests/GmailWatchTests.java [--offline]
 */
public class GmailWatchTests {

    static final Path ROOT = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    static final Path PLUGIN = ROOT.resolve("projects/t-kiwi/system/gmail-watch");
    static int passed = 0, failed = 0, skipped = 0;
    static final List<String> said = new ArrayList<>();
    static LocalDateTime now;

    public static void main(String[] args) throws Exception {
        test("quiet hours: plain, across midnight, off, invalid",            GmailWatchTests::quiet);
        test("decide: query, people only, already seen, mute, quiet hours",  GmailWatchTests::decide);
        test("mute: minutes, a time today or tomorrow, a date, off",         GmailWatchTests::muteParsing);
        test("seen ids are bounded and keep the newest",                     GmailWatchTests::seenBound);
        test("announce: one alert each, never twice",                        GmailWatchTests::announce);
        test("catch-up: the newest few one by one, the rest as a summary",   GmailWatchTests::catchUp);
        test("silence: held, then one summary when it ends",                 GmailWatchTests::heldThenSummary);
        test("a failed send is held, not lost",                              GmailWatchTests::failedSendHeld);
        test("restart: state file keeps seen ids, settings, mute",           GmailWatchTests::persistence);
        test("chat settings: validated, kept, reset",                        GmailWatchTests::chatSettings);
        test("contract: plugin.json triggers handled, subscribed, inputs read", GmailWatchTests::contract);
        if (List.of(args).contains("--offline")) { skipped++; System.out.println("  SKIP  installer gate (--offline)"); }
        else test("installer gate: isolated kernel, no vault → status answers", GmailWatchTests::gate);

        System.out.println("\n" + passed + " passed, " + failed + " failed, " + skipped + " skipped");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    /** A clean plugin: temp state file, the plugin.json config, a fixed clock, a recording notifier. */
    static void reset() throws Exception {
        GmailWatchPlugin.statePath = Files.createTempDirectory("gw-").resolve("gmail-watch.json");
        GmailWatchPlugin.baseConfig = KernelEvent.MAPPER.readTree(Files.readString(PLUGIN.resolve("plugin.json"))).path("config");
        now = LocalDateTime.of(2026, 12, 10, 14, 0);
        GmailWatchPlugin.clock = () -> now;
        said.clear();
        GmailWatchPlugin.notifier = said::add;
        clearMemory();
    }

    static void clearMemory() {
        synchronized (GmailWatchPlugin.LOCK) {
            GmailWatchPlugin.overrides = KernelEvent.MAPPER.createObjectNode();
            GmailWatchPlugin.held.clear();
            GmailWatchPlugin.seen.ids.clear();
            GmailWatchPlugin.mutedUntil = null;
            GmailWatchPlugin.uidValidity = 0;
            GmailWatchPlugin.lastUid = 0;
        }
    }

    static GmailWatchPlugin.Candidate person(String id) { return new GmailWatchPlugin.Candidate(id, "Ana <ana@example.com>", "Jantar " + id, "Vamos às 8?", true, true); }
    static GmailWatchPlugin.Candidate robot(String id) { return new GmailWatchPlugin.Candidate(id, "no-reply@shop.example.com", "Oferta", "", true, false); }
    static GmailWatchPlugin.Candidate other(String id) { return new GmailWatchPlugin.Candidate(id, "Bob <bob@example.com>", "Promo", "", false, true); }

    static JsonNode json(String s) throws Exception { return KernelEvent.MAPPER.readTree(s); }

    // ── 1. Decisions ──────────────────────────────────────────────────────────

    static void quiet() {
        var night = GmailWatchPlugin.Quiet.parse("22:00-07:00");
        check(night.contains(LocalTime.of(23, 30)) && night.contains(LocalTime.of(2, 0)) && night.contains(LocalTime.of(22, 0)), "inside the night");
        check(!night.contains(LocalTime.of(7, 0)) && !night.contains(LocalTime.of(12, 0)), "outside the night");
        var lunch = GmailWatchPlugin.Quiet.parse("12:00 - 13:30");
        check(lunch.contains(LocalTime.of(12, 45)) && !lunch.contains(LocalTime.of(13, 30)) && !lunch.contains(LocalTime.of(11, 59)), "same-day window");
        check(GmailWatchPlugin.Quiet.parse("7:00-9:00").contains(LocalTime.of(8, 0)), "H:mm accepted");
        check(GmailWatchPlugin.Quiet.parse("") == null && GmailWatchPlugin.Quiet.parse(null) == null, "blank = never quiet");
        check(!GmailWatchPlugin.Quiet.parse("08:00-08:00").contains(LocalTime.of(8, 0)), "empty window");
        for (String bad : List.of("22-07", "tonight", "25:00-07:00", "22:00"))
            expect(IllegalArgumentException.class, () -> GmailWatchPlugin.Quiet.parse(bad), bad);
    }

    static void decide() throws Exception {
        reset();
        var s = GmailWatchPlugin.settings();                      // plugin.json defaults: primary, people only, 23:00-07:00
        Set<String> none = Set.of();
        check(GmailWatchPlugin.decide(person("1"), s, none, now, null) == GmailWatchPlugin.Verdict.NOTIFY, "a person, primary, daytime");
        check(GmailWatchPlugin.decide(other("1"), s, none, now, null) == GmailWatchPlugin.Verdict.SKIP, "not in the query");
        check(GmailWatchPlugin.decide(robot("1"), s, none, now, null) == GmailWatchPlugin.Verdict.SKIP, "a robot with peopleOnly");
        var everyone = GmailWatchPlugin.Settings.of(GmailWatchPlugin.baseConfig, json("{\"peopleOnly\":false}"));
        check(GmailWatchPlugin.decide(robot("1"), everyone, none, now, null) == GmailWatchPlugin.Verdict.NOTIFY, "peopleOnly off lets robots through");
        check(GmailWatchPlugin.decide(person("1"), s, Set.of("1"), now, null) == GmailWatchPlugin.Verdict.SKIP, "already announced");
        check(GmailWatchPlugin.decide(person("1"), s, none, now, now.plusMinutes(30)) == GmailWatchPlugin.Verdict.HOLD, "muted");
        check(GmailWatchPlugin.decide(person("1"), s, none, now, now.minusMinutes(1)) == GmailWatchPlugin.Verdict.NOTIFY, "a mute that ended");
        check(GmailWatchPlugin.decide(person("1"), s, none, now.withHour(23).withMinute(15), null) == GmailWatchPlugin.Verdict.HOLD, "quiet hours at night");
        check(GmailWatchPlugin.decide(other("1"), s, none, now.withHour(23), null) == GmailWatchPlugin.Verdict.SKIP, "unwanted mail is not held either");
    }

    static void muteParsing() throws Exception {
        var t = LocalDateTime.of(2026, 12, 10, 14, 0);
        check(GmailWatchPlugin.muteUntil(json("{\"minutes\":90}"), t).equals(t.plusMinutes(90)), "minutes");
        check(GmailWatchPlugin.muteUntil(json("{\"until\":\"18:00\"}"), t).equals(t.withHour(18)), "later today");
        check(GmailWatchPlugin.muteUntil(json("{\"until\":\"8:00\"}"), t).equals(t.plusDays(1).withHour(8)), "a past time means tomorrow");
        check(GmailWatchPlugin.muteUntil(json("{\"until\":\"2026-12-12T09:30\"}"), t).equals(LocalDateTime.of(2026, 12, 12, 9, 30)), "a date");
        check(GmailWatchPlugin.muteUntil(json("{\"off\":true}"), t) == null, "off");
        check(GmailWatchPlugin.muteUntil(json("{\"minutes\":999999}"), t).equals(t.plusDays(14)), "capped at 14 days");
        expect(IllegalArgumentException.class, () -> GmailWatchPlugin.muteUntil(json("{}"), t), "nothing given");
        expect(IllegalArgumentException.class, () -> GmailWatchPlugin.muteUntil(json("{\"until\":\"soon\"}"), t), "bad until");
    }

    static void seenBound() {
        var s = new GmailWatchPlugin.Seen();
        for (int i = 0; i < GmailWatchPlugin.Seen.MAX + 50; i++) s.add("id" + i);
        check(s.list().size() == GmailWatchPlugin.Seen.MAX, "not bounded: " + s.list().size());
        check(!s.contains("id0") && s.contains("id" + (GmailWatchPlugin.Seen.MAX + 49)), "oldest kept instead of newest");
        s.add("id60");
        check(s.list().get(s.list().size() - 1).equals("id60"), "re-adding does not refresh");
    }

    // ── 2. Announcing ─────────────────────────────────────────────────────────

    static void announce() throws Exception {
        reset();
        int n = GmailWatchPlugin.offer(List.of(person("a1"), robot("a2"), other("a3"), person("a4")));
        check(n == 2 && said.size() == 2, "two alerts expected, got " + said);
        check(said.get(0).contains("Ana <ana@example.com>") && said.get(0).contains("Jantar a1") && said.get(0).contains("Vamos às 8?")
                && said.get(0).contains("(id a1)"), "alert text: " + said.get(0));
        GmailWatchPlugin.offer(List.of(person("a1"), person("a4")));      // a reconnect sees them again
        check(said.size() == 2, "announced twice: " + said);
        check(GmailWatchPlugin.format("{subject}|{id}", new GmailWatchPlugin.Candidate("x", "f", "", "", true, true)).equals("(sem assunto)|x"), "no subject");
    }

    static void catchUp() throws Exception {
        reset();
        List<GmailWatchPlugin.Candidate> burst = new ArrayList<>();
        for (int i = 1; i <= 8; i++) burst.add(person("c" + i));
        GmailWatchPlugin.offer(burst);
        check(said.size() == 1 + 5, "1 summary + 5 alerts expected, got " + said.size());
        check(said.get(0).startsWith("📬 3 e-mails chegaram enquanto eu estava desconectado") && said.get(0).contains("(id c3)"), "summary: " + said.get(0));
        check(said.get(5).contains("(id c8)"), "the newest is announced last");
    }

    static void heldThenSummary() throws Exception {
        reset();
        now = now.withHour(23).withMinute(30);                    // quiet hours
        GmailWatchPlugin.offer(List.of(person("h1"), person("h2")));
        check(said.isEmpty() && GmailWatchPlugin.held.size() == 2, "should be held");
        check(!GmailWatchPlugin.flushHeld() && said.isEmpty(), "flushed during quiet hours");
        now = now.plusHours(8);                                   // 07:30
        check(GmailWatchPlugin.flushHeld() && said.size() == 1, "no summary after quiet hours");
        check(said.get(0).startsWith("📬 2 e-mails chegaram enquanto os avisos estavam em silêncio") && said.get(0).contains("Jantar h2"), said.get(0));
        check(GmailWatchPlugin.held.isEmpty() && !GmailWatchPlugin.flushHeld(), "held not cleared");
        GmailWatchPlugin.offer(List.of(person("h1")));
        check(said.size() == 1, "a held message was announced again");

        // a mute from the chat, then turned off: the summary comes at once
        reset();
        GmailWatchPlugin.mute(json("{\"minutes\":60}"));
        GmailWatchPlugin.offer(List.of(person("m1")));
        check(said.isEmpty(), "muted but announced");
        check(String.valueOf(GmailWatchPlugin.mute(json("{\"off\":true}"))).contains("religados") && said.size() == 1 && said.get(0).contains("(id m1)"), "unmute did not flush: " + said);
    }

    static void failedSendHeld() throws Exception {
        reset();
        GmailWatchPlugin.notifier = text -> { throw new IllegalStateException("kernel away"); };
        GmailWatchPlugin.offer(List.of(person("f1")));
        check(GmailWatchPlugin.held.size() == 1, "a failed alert was lost");
        GmailWatchPlugin.notifier = said::add;
        check(GmailWatchPlugin.flushHeld() && said.size() == 1 && said.get(0).contains("(id f1)"), "not delivered later: " + said);
    }

    static void persistence() throws Exception {
        reset();
        GmailWatchPlugin.offer(List.of(person("p1")));
        GmailWatchPlugin.configure(json("{\"quietHours\":\"off\",\"notifyQuery\":\"from:bank.example.com\"}"));
        GmailWatchPlugin.mute(json("{\"until\":\"18:00\"}"));
        synchronized (GmailWatchPlugin.LOCK) { GmailWatchPlugin.uidValidity = 7; GmailWatchPlugin.lastUid = 4242; }
        GmailWatchPlugin.save();
        clearMemory();                                            // a restart
        GmailWatchPlugin.load();
        check(GmailWatchPlugin.seen.contains("p1"), "seen id forgotten");
        check(GmailWatchPlugin.lastUid == 4242 && GmailWatchPlugin.uidValidity == 7, "uid position forgotten");
        check(GmailWatchPlugin.mutedUntil != null && GmailWatchPlugin.mutedUntil.getHour() == 18, "mute forgotten");
        var s = GmailWatchPlugin.settings();
        check(s.notifyQuery().equals("from:bank.example.com") && s.quietHours().isEmpty(), "settings forgotten: " + s);
        Files.writeString(GmailWatchPlugin.statePath, "{ not json");
        clearMemory();
        GmailWatchPlugin.load();                                  // a broken file is not fatal
        check(GmailWatchPlugin.settings().notifyQuery().equals("category:primary"), "broken state file not ignored");
    }

    // ── 3. Settings and contract ──────────────────────────────────────────────

    static void chatSettings() throws Exception {
        reset();
        GmailWatchPlugin.wake();                                  // no watch running: harmless
        expect(IllegalArgumentException.class, () -> GmailWatchPlugin.configure(json("{\"quietHours\":\"late\"}")), "bad quiet hours");
        expect(IllegalArgumentException.class, () -> GmailWatchPlugin.configure(json("{\"notifyQuery\":\"  \"}")), "empty query");
        @SuppressWarnings("unchecked")
        var st = (Map<String, Object>) GmailWatchPlugin.configure(json("{\"peopleOnly\":false,\"quietHours\":\"22:00-06:00\"}"));
        check(Boolean.FALSE.equals(st.get("peopleOnly")) && "22:00-06:00".equals(st.get("quietHours")), "not applied: " + st);
        check(st.containsKey("status") && st.containsKey("alertsSent"), "config does not answer the status");
        GmailWatchPlugin.configure(json("{\"reset\":true}"));
        var s = GmailWatchPlugin.settings();
        check(s.peopleOnly() && s.quietHours().equals("23:00-07:00"), "reset did not restore defaults: " + s);
        check(s.idleRefreshMinutes() < 29, "IDLE must be renewed before Gmail drops it at ~29 min");
    }

    static void contract() throws Exception {
        JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(PLUGIN.resolve("plugin.json")));
        PluginInstallerTool.parseAndValidatePluginJson(pj.toString());
        String src = Files.readString(PLUGIN.resolve("GmailWatchPlugin.java"));
        Set<String> subs = new HashSet<>(), pubs = new HashSet<>();
        pj.path("subscribes").forEach(n -> subs.add(n.asText()));
        pj.path("publishes").forEach(n -> pubs.add(n.asText()));
        List<String> problems = new ArrayList<>();
        if (!"system".equals(pj.path("type").asText()) || !"persistent".equals(pj.path("lifecycle").path("mode").asText()))
            problems.add("must be a persistent system plugin");
        if (!subs.contains("capability.bid.request")) problems.add("no capability.bid.request");
        for (String e : List.of("owner.notify", "capability.result", "capability.error", "capability.register"))
            if (!pubs.contains(e)) problems.add("does not publish " + e);
        for (JsonNode cap : pj.path("capabilities")) {
            String trig = cap.path("triggerEvent").asText();
            if (!src.contains("\"" + trig + "\"")) problems.add(trig + " never handled");
            if (!subs.contains(trig)) problems.add(trig + " not subscribed");
            cap.path("inputSchema").path("properties").fieldNames().forEachRemaining(f -> {
                if (!src.contains("\"" + f + "\"")) problems.add(cap.path("name").asText() + ": input " + f + " never read");
            });
        }
        for (var it = pj.path("config").fieldNames(); it.hasNext(); ) {
            String f = it.next();
            if (!src.contains("\"" + f + "\"")) problems.add("config." + f + " never read");
        }
        if (!problems.isEmpty()) throw new AssertionError(String.join("; ", problems));
    }

    // ── 4. Installer gate ─────────────────────────────────────────────────────

    static void gate() throws Exception {
        Path dest = ROOT.resolve("projects/t-kiwi/system/_gw-test");
        try {
            var cases = PluginInstallerTool.loadSuite(PLUGIN);
            check(!cases.isEmpty(), "no regression.json");
            JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(PLUGIN.resolve("plugin.json")));
            PluginInstallerTool.deleteDirectory(dest);
            PluginInstallerTool.copyDir(PLUGIN, dest);
            PluginInstallerTool.prebuild(dest, "GmailWatchPlugin.java", null);
            System.out.println("        " + PluginInstallerTool.smokeGate(ROOT, dest, pj, null, cases, cases.size(), null));
        } finally {
            for (int i = 0; i < 20 && Files.exists(dest); i++) {
                try { PluginInstallerTool.deleteDirectory(dest); } catch (Exception ignored) {}
                if (Files.exists(dest)) Thread.sleep(250);
            }
        }
    }

    // ── Harness ───────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try { b.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void expect(Class<? extends Throwable> type, Body b, String what) {
        try { b.run(); } catch (Throwable t) { if (type.isInstance(t)) return; throw new AssertionError(what + ": " + t); }
        throw new AssertionError(what + ": no " + type.getSimpleName());
    }

    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
}
