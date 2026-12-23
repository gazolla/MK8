///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/system/evolver/EvolverPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * EvolverTests — what the evolver does with each proposal, round by round (system/evolver).
 *
 * Run from anywhere:   jbang tests/EvolverTests.java
 * The capability calls are stubbed: each test scripts the proposals (tool.plugin.proposals), the
 * incidents (system.triage.incidents, filtered by since as the triage does) and whether a rollback
 * or a check succeeds; the notes the owner would get are recorded. The configuration is the
 * plugin's own plugin.json: every time limit and every text comes from it.
 */
public class EvolverTests {

    static int passed = 0, failed = 0;
    static final Path PLUGIN = Path.of("projects/t-kiwi/system/evolver/plugin.json");
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 18, 9, 0);   // UTC in these tests
    static final List<String> calls = new ArrayList<>(), notes = new ArrayList<>();
    static ArrayNode proposals, incidents;
    static boolean rollbackOk, checkOk;
    static JsonNode cfg;

    public static void main(String[] args) throws Exception {
        cfg = KernelEvent.MAPPER.readTree(PLUGIN.toFile()).path("evolver");
        test("the configuration is plugin.json's: every limit and every text",       EvolverTests::configured);
        test("a new problem after the change: rolled back, the owner told once",      EvolverTests::regressionRollsBack);
        test("the grace minutes, an ignored rule and another plugin do not count",  EvolverTests::notCounted);
        test("the new version crashed (plugin-crashed, informado): rolled back",      EvolverTests::crashCounts);
        test("an incident named by one of its capabilities counts",                   EvolverTests::byCapability);
        test("an old problem happening again after the change: rolled back",         EvolverTests::againAfter);
        test("an old incident that only got a step (updated, not seen): nothing",   EvolverTests::onlyAStep);
        test("verified only after observeHours, with the regression cases passing",   EvolverTests::verified);
        test("the regression cases failing at the end: rolled back",                  EvolverTests::checkFails);
        test("no autoRollback: the owner is told how to undo it",                     EvolverTests::noAutoRollback);
        test("a rollback refused: the owner is told why",                             EvolverTests::rollbackRefused);
        test("a waiting proposal: reminded, at most maxReminders, then expired once", EvolverTests::reminders);
        test("applied before the evolver ran: left alone",                            EvolverTests::before);
        test("undone by the owner while watched: no verdict of its own",              EvolverTests::undoneByOwner);
        test("at most maxNotesPerRound notes in one round; the rest the next",        EvolverTests::noteLimit);
        test("the verdicts survive a restart: no note twice",                         EvolverTests::restart);
        test("system.evolver.status: all, one, unknown",                              EvolverTests::status);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void configured() throws Exception {
        fresh();
        check(EvolverPlugin.observeHours == cfg.path("observeHours").asLong() && EvolverPlugin.graceMinutes == cfg.path("graceMinutes").asLong()
                && EvolverPlugin.maxReminders == cfg.path("maxReminders").asInt() && EvolverPlugin.expireAfterDays == cfg.path("expireAfterDays").asLong()
                && EvolverPlugin.autoRollback == cfg.path("autoRollback").asBoolean() && EvolverPlugin.recheck == cfg.path("recheck").asBoolean(),
                "limits read from plugin.json");
        for (String k : List.of("rolledBack", "regressed", "rollbackFailed", "verified", "remind", "expired", "checkFailed", "incident"))
            check(!cfg.path("messages").path(k).asText("").isBlank() && EvolverPlugin.messages.get(k).equals(cfg.path("messages").path(k).asText()), "text " + k);
        check(EvolverPlugin.ignoreRules.contains("network") && !EvolverPlugin.ignoreRules.contains("plugin-crashed"),
                "the environment's rules ignored, a crash counted: " + EvolverPlugin.ignoreRules);
    }

    static void regressionRollsBack() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        at(T0.plusMinutes(5));
        incident(7, "X", "aberto", "X caiu", T0.plusHours(2), T0.plusHours(2));
        check(round().isEmpty() && notes.isEmpty(), "within the grace minutes: nothing yet");
        at(T0.plusHours(3));
        round();
        check(calls.contains("tool.plugin.rollback {\"proposalId\":\"p-tool-x-1\"}"), "rolled back: " + calls);
        check(notes.size() == 1 && notes.get(0).equals(msg("rolledBack", "p-tool-x-1", "tool-x", "problem", msg("incident", null, null, "incident", "#7", "title", "X caiu"))),
                "the configured note: " + notes);
        check("rolled_back".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict), "verdict");
        at(T0.plusHours(4));
        round();
        check(notes.size() == 1 && calls.stream().filter(c -> c.startsWith("tool.plugin.rollback")).count() == 1, "once: " + calls);
    }

    static void notCounted() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        incident(1, "X", "aberto", "during the change", T0.plusMinutes(2), T0.plusMinutes(3));     // before since: not returned
        incident(2, "tool-x", "informado", "transient", T0.plusHours(1), T0.plusHours(1)).put("rule", "network");
        incident(3, "tool-y", "aberto", "someone else", T0.plusHours(1), T0.plusHours(1));
        incident(5, "tool.y.run", "aberto", "nor its capability", T0.plusHours(1), T0.plusHours(1));
        at(T0.plusHours(2));
        round();
        check(notes.isEmpty() && !calls.toString().contains("rollback"), "nothing to do: " + calls + notes);
        check("watching".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict), "still watching");
    }

    /** The bench's case: the new version crashed; the triage answers it "informado" (plugin-crashed), and it counts. */
    static void crashCounts() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        incident(9, "tool-x", "informado", "tool-x: stopped unexpectedly (exit code 1)", T0.plusHours(1), T0.plusHours(1)).put("rule", "plugin-crashed");
        at(T0.plusHours(2)); round();
        check(calls.contains("tool.plugin.rollback {\"proposalId\":\"p-tool-x-1\"}") && notes.get(0).contains("#9"), "a crash rolls it back: " + calls);
    }

    static void byCapability() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        incident(8, "tool.x.run", "aberto", "its plugin did not start", T0.plusHours(1), T0.plusHours(1));
        at(T0.plusHours(2)); round();
        check(calls.contains("tool.plugin.rollback {\"proposalId\":\"p-tool-x-1\"}") && notes.get(0).contains("#8"), "matched by its capability: " + calls);
    }

    /** The bench's case too: the triage counts a crash again on the same incident, opened before the change. */
    static void againAfter() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        incident(4, "TOOL-X", "informado", "old trouble", T0.minusDays(1), T0.plusHours(1)).put("rule", "plugin-crashed");
        at(T0.plusHours(2)); round();
        check(calls.contains("tool.plugin.rollback {\"proposalId\":\"p-tool-x-1\"}") && notes.size() == 1 && notes.get(0).contains("#4"),
                "it happened again after the change: rolled back: " + calls + notes);
    }

    static void onlyAStep() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        incident(4, "tool-x", "tentando", "old trouble", T0.minusDays(1), T0.plusHours(1)).put("seen", T0.minusDays(1).toString());
        at(T0.plusHours(2)); round();
        check(notes.isEmpty() && !calls.toString().contains("rollback"), "a step on an old incident is not the problem again: " + calls);
        check("watching".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict), "still watching");
    }

    static void verified() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        at(T0.plusHours(EvolverPlugin.observeHours).minusMinutes(1));
        round();
        check(notes.isEmpty() && !calls.toString().contains("tool.plugin.check"), "not yet");
        at(T0.plusHours(EvolverPlugin.observeHours));
        round();
        check(calls.contains("tool.plugin.check {\"id\":\"tool-x\"}"), "its regression cases ran: " + calls);
        check(notes.equals(List.of(msg("verified", "p-tool-x-1", "tool-x", "hours", String.valueOf(EvolverPlugin.observeHours)))), "verified: " + notes);
    }

    static void checkFails() throws Exception {
        fresh();
        checkOk = false;
        applied("p-tool-x-1", "tool-x", "X", T0);
        at(T0.plusHours(EvolverPlugin.observeHours + 1));
        round();
        check(calls.contains("tool.plugin.rollback {\"proposalId\":\"p-tool-x-1\"}"), "rolled back: " + calls);
        check(notes.size() == 1 && notes.get(0).contains("case 2 failed"), "says why: " + notes);
    }

    static void noAutoRollback() throws Exception {
        fresh();
        EvolverPlugin.autoRollback = false;
        applied("p-tool-x-1", "tool-x", "X", T0);
        incident(7, "X", "aberto", "X caiu", T0.plusHours(2), T0.plusHours(2));
        at(T0.plusHours(3));
        round();
        check(!calls.toString().contains("rollback") && notes.size() == 1 && notes.get(0).contains("reverta a proposta p-tool-x-1"), "told how: " + notes);
        check("regressed".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict), "verdict");
    }

    static void rollbackRefused() throws Exception {
        fresh();
        rollbackOk = false;
        applied("p-tool-x-1", "tool-x", "X", T0);
        incident(7, "X", "aberto", "X caiu", T0.plusHours(2), T0.plusHours(2));
        at(T0.plusHours(3));
        round();
        check(notes.size() == 1 && notes.get(0).contains("changed since it was applied"), "the installer's reason: " + notes);
        check("regressed".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict), "verdict");
    }

    static void reminders() throws Exception {
        fresh();
        proposed("p-tool-x-1", "tool-x", T0);
        long every = EvolverPlugin.remindAfterHours;
        at(T0.plusHours(every).minusMinutes(1)); round();
        check(notes.isEmpty(), "too soon");
        for (int k = 1; k <= EvolverPlugin.maxReminders + 1; k++) { at(T0.plusHours(every * k)); round(); }
        check(notes.size() == EvolverPlugin.maxReminders && notes.get(0).contains("aplique a proposta p-tool-x-1"), "at most maxReminders: " + notes);
        at(T0.plusDays(EvolverPlugin.expireAfterDays)); round();
        check(notes.size() == EvolverPlugin.maxReminders + 1
                && notes.getLast().equals(msg("expired", "p-tool-x-1", "tool-x", "days", String.valueOf(EvolverPlugin.expireAfterDays))), "expired once: " + notes);
        at(T0.plusDays(EvolverPlugin.expireAfterDays + 3)); round();
        check(notes.size() == EvolverPlugin.maxReminders + 1, "then silence");
        applied("p-tool-x-1", "tool-x", "X", T0.plusDays(EvolverPlugin.expireAfterDays + 3));   // the owner applies it after all
        at(T0.plusDays(EvolverPlugin.expireAfterDays + 4)); round();
        check(notes.size() == EvolverPlugin.maxReminders + 2 && notes.getLast().startsWith("✅"), "then watched like any other: " + notes);
    }

    static void before() throws Exception {
        fresh();
        EvolverPlugin.state.since = T0.toString();
        applied("p-tool-x-1", "tool-x", "X", T0.minusDays(3));
        incident(7, "X", "aberto", "X caiu", T0.plusHours(1), T0.plusHours(1));
        at(T0.plusHours(2)); round();
        check(notes.isEmpty() && !calls.toString().contains("rollback"), "left alone");
        check("before".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict), "verdict before");
    }

    static void undoneByOwner() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        at(T0.plusHours(1)); round();
        ((ObjectNode) proposals.get(0)).put("status", "rolled_back");
        incident(7, "X", "aberto", "X caiu", T0.plusHours(2), T0.plusHours(2));
        at(T0.plusHours(3)); round();
        check(notes.isEmpty() && !calls.toString().contains("tool.plugin.rollback"), "nothing undone twice: " + calls);
        check("rolled_back".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict), "recorded as the owner left it");
    }

    static void noteLimit() throws Exception {
        fresh();
        int n = EvolverPlugin.maxNotesPerRound + 2;
        for (int k = 0; k < n; k++) applied("p-tool-" + k + "-1", "tool-" + k, "T" + k, T0);
        at(T0.plusHours(EvolverPlugin.observeHours));
        round();
        check(notes.size() == EvolverPlugin.maxNotesPerRound, "the limit: " + notes.size());
        round();
        check(notes.size() == n, "the rest next round: " + notes.size());
    }

    static void restart() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        proposed("p-tool-y-1", "tool-y", T0);
        at(T0.plusHours(EvolverPlugin.observeHours)); round();
        int before = notes.size();
        EvolverPlugin.state = new EvolverPlugin.State();
        EvolverPlugin.load();
        check("verified".equals(EvolverPlugin.state.proposals.get("p-tool-x-1").verdict)
                && EvolverPlugin.state.proposals.get("p-tool-y-1").reminders == 1, "kept: " + EvolverPlugin.state.proposals.keySet());
        round();
        check(notes.size() == before, "no note twice: " + notes);
    }

    static void status() throws Exception {
        fresh();
        applied("p-tool-x-1", "tool-x", "X", T0);
        at(T0.plusHours(1)); round();
        JsonNode all = KernelEvent.MAPPER.valueToTree(EvolverPlugin.status(KernelEvent.MAPPER.readTree("{}")));
        check(all.path("proposals").path("p-tool-x-1").path("verdict").asText().equals("watching")
                && all.path("observeHours").asLong() == EvolverPlugin.observeHours, "all: " + all);
        JsonNode one = KernelEvent.MAPPER.valueToTree(EvolverPlugin.status(KernelEvent.MAPPER.readTree("{\"proposalId\":\"p-tool-x-1\"}")));
        check(one.path("followed").path("plugin").asText().equals("tool-x"), "one: " + one);
        try { EvolverPlugin.status(KernelEvent.MAPPER.readTree("{\"proposalId\":\"p-nope\"}")); check(false, "unknown must fail"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("p-nope"), e.getMessage()); }
    }

    // ── Stubs ─────────────────────────────────────────────────────────────────

    static void fresh() throws Exception {
        calls.clear(); notes.clear();
        proposals = KernelEvent.MAPPER.createArrayNode();
        incidents = KernelEvent.MAPPER.createArrayNode();
        rollbackOk = true; checkOk = true;
        EvolverPlugin.configure(cfg);
        EvolverPlugin.zone = ZoneOffset.UTC;
        EvolverPlugin.state = new EvolverPlugin.State();
        EvolverPlugin.state.since = T0.minusDays(30).toString();
        EvolverPlugin.stateFile = Files.createTempDirectory("mk8evolver").resolve("evolver.json");
        EvolverPlugin.notifier = notes::add;
        at(T0);
        EvolverPlugin.invoker = (cap, input, timeout) -> {
            String in = KernelEvent.MAPPER.writeValueAsString(input);
            calls.add(cap + " " + in);
            return switch (cap) {
                case "tool.plugin.proposals"   -> ok(proposals);
                case "system.triage.incidents" -> {
                    LocalDateTime since = LocalDateTime.parse(KernelEvent.MAPPER.readTree(in).path("since").asText());
                    ArrayNode after = KernelEvent.MAPPER.createArrayNode();
                    for (JsonNode i : incidents) if (LocalDateTime.parse(i.path("updated").asText()).isAfter(since)) after.add(i);
                    yield ok(KernelEvent.MAPPER.createObjectNode().put("level", "normal").set("incidents", after));
                }
                case "tool.plugin.rollback" -> rollbackOk ? ok(KernelEvent.MAPPER.valueToTree("rolled back"))
                        : new KernelClient.Reply("capability.error", "{\"error\":\"tools/tool-x changed since it was applied\"}");
                case "tool.plugin.check" -> checkOk ? ok(KernelEvent.MAPPER.valueToTree("check passed"))
                        : new KernelClient.Reply("capability.error", "{\"error\":\"case 2 failed\"}");
                default -> null;
            };
        };
    }

    static KernelClient.Reply ok(JsonNode result) throws Exception {
        return new KernelClient.Reply("capability.result", KernelEvent.MAPPER.writeValueAsString(Map.of("result", result)));
    }

    static void at(LocalDateTime t) { EvolverPlugin.clock = () -> t; }

    static List<String> round() throws Exception { return EvolverPlugin.round(); }

    static ObjectNode proposal(String id, String plugin) {
        for (JsonNode p : proposals) if (p.path("id").asText().equals(id)) return (ObjectNode) p;
        ObjectNode p = proposals.addObject().put("id", id).put("type", "tool").put("name", plugin).put("plugin", plugin);
        p.putArray("capabilities").add(plugin.replace('-', '.') + ".run");
        return p;
    }

    static void applied(String id, String plugin, String logName, LocalDateTime at) {
        ObjectNode p = proposal(id, plugin).put("status", "applied").put("logName", logName).put("appliedAt", at.toInstant(ZoneOffset.UTC).toString());
        if (!p.has("createdAt")) p.put("createdAt", at.minusHours(1).toInstant(ZoneOffset.UTC).toString());
    }

    static void proposed(String id, String plugin, LocalDateTime at) {
        proposal(id, plugin).put("status", "proposed").put("createdAt", at.toInstant(ZoneOffset.UTC).toString());
    }

    static ObjectNode incident(int id, String source, String status, String title, LocalDateTime opened, LocalDateTime updated) {
        return incidents.addObject().put("rule", "").put("id", "#" + id).put("title", title).put("status", status).put("count", 1)
                .put("source", source).put("opened", opened.toString()).put("seen", updated.toString()).put("updated", updated.toString());
    }

    /** The configured text with its placeholders filled, as the owner would read it. */
    static String msg(String key, String id, String plugin, String... kv) {
        String t = cfg.path("messages").path(key).asText();
        if (id != null) t = t.replace("{id}", id).replace("{plugin}", plugin);
        for (int k = 0; k < kv.length; k += 2) t = t.replace("{" + kv[k] + "}", kv[k + 1]);
        return t;
    }

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static void test(String name, ThrowingRunnable r) {
        try { r.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " — " + t.getMessage()); }
    }

    interface ThrowingRunnable { void run() throws Exception; }
}
