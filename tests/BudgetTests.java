///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/system/budget/BudgetPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

/**
 * BudgetTests — daily limits and capability allow-lists (system/budget).
 *
 * Run from anywhere:   jbang tests/BudgetTests.java
 * The plugin runs in-process with the real policies from its plugin.json and a throw-away state file.
 */
public class BudgetTests {

    static int passed = 0, failed = 0;
    static final Path PLUGIN_DIR = Path.of(System.getProperty("user.dir")).resolve("projects/Kiwi/system/budget");

    public static void main(String[] args) throws Exception {
        BudgetPlugin.configure(KernelEvent.MAPPER.readTree(PLUGIN_DIR.resolve("plugin.json").toFile()).path("budget"));

        test("a subject without a policy is unlimited",                 BudgetTests::unlimited);
        test("daily limit: spends until the limit, then refuses",       BudgetTests::dailyLimit);
        test("a refused request spends nothing",                        BudgetTests::refusalSpendsNothing);
        test("capabilities outside the allow-list are refused",         BudgetTests::allowList);
        test("usage resets on a new day and survives a restart",        BudgetTests::newDayAndRestart);
        test("status shows limits, usage and allowed capabilities",     BudgetTests::status);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void unlimited() throws Exception {
        fresh();
        for (int i = 0; i < 50; i++)
            check(authorize("assistant", "{\"workflow\":1,\"tasks\":9}", "[\"tool.email.send\"]").path("allowed").asBoolean(),
                    "assistant has no policy");
    }

    static void dailyLimit() throws Exception {
        fresh();
        int limit = BudgetPlugin.policies.get("steward").daily().get("cycle");
        for (int i = 1; i <= limit; i++) {
            JsonNode r = authorize("steward", "{\"cycle\":1}", "[]");
            check(r.path("allowed").asBoolean(), "cycle " + i + " allowed");
            check(r.path("remaining").path("cycle").asInt() == limit - i, "remaining counts down: " + r);
        }
        JsonNode r = authorize("steward", "{\"cycle\":1}", "[]");
        check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains("daily cycle limit"), "limit reached: " + r);
    }

    static void refusalSpendsNothing() throws Exception {
        fresh();
        int tasks = BudgetPlugin.policies.get("steward").daily().get("tasks");
        check(!authorize("steward", "{\"workflow\":1,\"tasks\":" + (tasks + 1) + "}", "[]").path("allowed").asBoolean(),
                "too many tasks refused");
        JsonNode r = authorize("steward", "{\"workflow\":1,\"tasks\":1}", "[]");
        check(r.path("allowed").asBoolean(), "a fitting request still passes: " + r);
        int wf = BudgetPlugin.policies.get("steward").daily().get("workflow");
        check(r.path("remaining").path("workflow").asInt() == wf - 1, "the refused one spent no workflow: " + r);
    }

    static void allowList() throws Exception {
        fresh();
        check(authorize("steward", "{\"workflow\":1}", "[\"agent.research\",\"tool.search.query\"]").path("allowed").asBoolean(),
                "reversible capabilities allowed");
        for (String irreversible : new String[]{"tool.email.send", "agent.write", "tool.filesystem.op", "agent.create"}) {
            JsonNode r = authorize("steward", "{\"workflow\":1}", "[\"agent.research\",\"" + irreversible + "\"]");
            check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains(irreversible), irreversible + " refused: " + r);
        }
        var p = new BudgetPlugin.Policy(java.util.Map.of(), java.util.List.of("tool.search.*"));
        check(p.allows("tool.search.query"), "wildcard prefix matches");
        check(!p.allows("tool.wikipedia.lookup"), "wildcard does not widen to other tools");
    }

    static void newDayAndRestart() throws Exception {
        fresh();
        BudgetPlugin.today = () -> LocalDate.of(2026, 11, 29);
        int limit = BudgetPlugin.policies.get("steward").daily().get("workflow");
        for (int i = 0; i < limit; i++) authorize("steward", "{\"workflow\":1}", "[]");
        check(!authorize("steward", "{\"workflow\":1}", "[]").path("allowed").asBoolean(), "exhausted today");
        // "Restart": nothing in memory; the state file is all there is.
        check(!authorize("steward", "{\"workflow\":1}", "[]").path("allowed").asBoolean(), "still exhausted after a restart");
        BudgetPlugin.today = () -> LocalDate.of(2026, 11, 30);
        check(authorize("steward", "{\"workflow\":1}", "[]").path("allowed").asBoolean(), "a new day starts fresh");
        BudgetPlugin.today = LocalDate::now;
    }

    static void status() throws Exception {
        fresh();
        authorize("steward", "{\"cycle\":2}", "[]");
        JsonNode s = ok(call("status", "{\"subject\":\"steward\"}")).path("subjects").path("steward");
        check(s.path("usedToday").path("cycle").asInt() == 2, "usage shown: " + s);
        check(s.path("daily").path("workflow").asInt() > 0, "limits shown");
        check(s.path("capabilities").toString().contains("agent.research"), "allow-list shown");
    }

    // ── Driving the plugin ────────────────────────────────────────────────────

    static void fresh() throws Exception {
        BudgetPlugin.stateFile = Files.createTempDirectory("mk8budget").resolve("budget.json");
    }

    static JsonNode authorize(String subject, String spend, String caps) throws Exception {
        return ok(call("authorize", "{\"subject\":\"" + subject + "\",\"spend\":" + spend + ",\"capabilities\":" + caps + "}"));
    }

    static JsonNode call(String op, String input) throws Exception {
        var bus = new ByteArrayOutputStream();
        BudgetPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.budget." + op,
                "{\"name\":\"budget." + op + "\",\"input\":" + input + "}", "engine", "c1", "s1")), bus);
        var in = new ByteArrayInputStream(bus.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().startsWith("capability.")) return e;
        }
        throw new AssertionError("no reply published");
    }

    static JsonNode ok(JsonNode reply) throws Exception {
        check(reply.path("type").asText().equals("capability.result"), "expected a result, got " + reply);
        return KernelEvent.MAPPER.readTree(reply.path("payload").asText()).path("result");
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
