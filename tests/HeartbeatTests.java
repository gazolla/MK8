///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/system/heartbeat/HeartbeatPlugin.java

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * HeartbeatTests — when a tick starts a steward cycle and when it must not (system/heartbeat).
 *
 * Run from anywhere:   jbang tests/HeartbeatTests.java
 * The capability calls are stubbed: each test scripts what context.status and budget.authorize
 * answer and records what the heartbeat invoked.
 */
public class HeartbeatTests {

    static int passed = 0, failed = 0;
    static final List<String> calls = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        test("no active goal: no budget spent, no cycle",            HeartbeatTests::noGoal);
        test("budget refuses: no cycle",                              HeartbeatTests::budgetDenied);
        test("budget unavailable: no cycle (fail closed)",            HeartbeatTests::budgetUnavailable);
        test("active goal + budget: one cycle on the target",         HeartbeatTests::startsCycle);
        test("a running cycle is never overlapped",                   HeartbeatTests::noOverlap);
        test("incident: handed to the target with notes",             HeartbeatTests::incidentHanded);
        test("incident: the target's own problems are not sent back", HeartbeatTests::incidentOwn);
        test("next cycle in the future: wait, no budget spent",      HeartbeatTests::nextCycleWaits);
        test("next cycle reached: one cycle, then wait for a new one", HeartbeatTests::nextCycleDue);
        test("no next cycle: cycles stay fallbackSeconds apart",      HeartbeatTests::noNextCycleSpacing);
        test("several goals: the most overdue gets the cycle, with its pasta", HeartbeatTests::severalGoals);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void noGoal() throws Exception {
        stub(false, "{\"allowed\":true}", null);
        check(HeartbeatPlugin.tick().equals("no-goal"), "outcome no-goal");
        check(calls.equals(List.of("context.status")), "only the status was asked: " + calls);
    }

    static void budgetDenied() throws Exception {
        stub(true, "{\"allowed\":false,\"reason\":\"daily cycle limit reached\"}", null);
        check(HeartbeatPlugin.tick().equals("denied"), "outcome denied");
        check(!calls.contains("agent.steward"), "steward not invoked: " + calls);
    }

    static void budgetUnavailable() throws Exception {
        stub(true, null, null);
        check(HeartbeatPlugin.tick().equals("denied"), "outcome denied");
        check(!calls.contains("agent.steward"), "steward not invoked: " + calls);
    }

    static void startsCycle() throws Exception {
        var done = new CountDownLatch(1);
        stub(true, "{\"allowed\":true,\"remaining\":{\"cycle\":3}}", done);
        check(HeartbeatPlugin.tick().equals("started"), "outcome started");
        check(done.await(5, TimeUnit.SECONDS), "target invoked");
        check(calls.equals(List.of("context.status", "budget.authorize", "agent.steward")), "order: " + calls);
        waitIdle();
    }

    static void noOverlap() throws Exception {
        var release = new CountDownLatch(1);
        stub(true, "{\"allowed\":true}", null);
        HeartbeatPlugin.Invoker base = HeartbeatPlugin.invoker;
        HeartbeatPlugin.invoker = (cap, in, t) -> {
            if (cap.equals("agent.steward")) { calls.add(cap); release.await(5, TimeUnit.SECONDS); return reply("{\"result\":\"ok\"}"); }
            return base.invoke(cap, in, t);
        };
        check(HeartbeatPlugin.tick().equals("started"), "first tick starts");
        check(HeartbeatPlugin.tick().equals("busy"), "second tick while running is skipped");
        release.countDown();
        waitIdle();
        check(calls.stream().filter("agent.steward"::equals).count() == 1, "one cycle only: " + calls);
    }

    static void incidentHanded() throws Exception {
        List<Object> inputs = new ArrayList<>();
        stub(false, "{\"allowed\":true}", null);
        HeartbeatPlugin.Invoker base = HeartbeatPlugin.invoker;
        HeartbeatPlugin.invoker = (cap, in, t) -> { if (cap.equals("agent.steward")) inputs.add(in); return base.invoke(cap, in, t); };
        check(HeartbeatPlugin.incident("MCP", "notes failed to start").equals("handed"), "outcome handed");
        check(calls.equals(List.of("budget.authorize", "agent.steward")), "budget first, no goal needed: " + calls);
        check(inputs.get(0).toString().equals("{\"action\":\"incident\",\"notes\":\"MCP: notes failed to start\"}"), "input: " + inputs);
    }

    static void incidentOwn() throws Exception {
        stub(true, "{\"allowed\":true}", null);
        for (String own : List.of("STEWARD", "heartbeat", "agent.steward"))
            check(HeartbeatPlugin.incident(own, "x").equals("own"), own + " not sent back");
        check(calls.isEmpty(), "nothing invoked: " + calls);
    }

    static final java.time.LocalDateTime T0 = java.time.LocalDateTime.of(2026, 12, 3, 8, 0);

    static void nextCycleWaits() throws Exception {
        stub(true, "{\"allowed\":true}", null, "2026-12-03T09:00");
        HeartbeatPlugin.clock = () -> T0;
        check(HeartbeatPlugin.tick().equals("waiting"), "before the time: waiting");
        check(calls.equals(List.of("context.status")), "only the status was asked: " + calls);
    }

    static void nextCycleDue() throws Exception {
        stub(true, "{\"allowed\":true}", null, "2026-12-03T08:00");
        HeartbeatPlugin.clock = () -> T0;
        check(HeartbeatPlugin.tick().equals("started"), "at the time: started");
        waitIdle();
        HeartbeatPlugin.clock = () -> T0.plusMinutes(15);
        check(HeartbeatPlugin.tick().equals("waiting"), "same time left unchanged: wait (fallback spacing)");
        stub(true, "{\"allowed\":true}", null, "2026-12-03T08:30");
        HeartbeatPlugin.lastStarted.put("", T0);
        HeartbeatPlugin.clock = () -> T0.plusMinutes(30);
        check(HeartbeatPlugin.tick().equals("started"), "a newer time set by the agent: started when reached");
        waitIdle();
    }

    static void noNextCycleSpacing() throws Exception {
        stub(true, "{\"allowed\":true}", null);
        HeartbeatPlugin.clock = () -> T0;
        check(HeartbeatPlugin.tick().equals("started"), "first cycle runs (as before)");
        waitIdle();
        HeartbeatPlugin.clock = () -> T0.plusMinutes(15);
        check(HeartbeatPlugin.tick().equals("waiting"), "15 min later: waiting");
        HeartbeatPlugin.clock = () -> T0.plusSeconds(HeartbeatPlugin.fallbackSeconds);
        check(HeartbeatPlugin.tick().equals("started"), "after fallbackSeconds: started");
        waitIdle();
        stub(true, "{\"allowed\":true}", null, "não é data");
        HeartbeatPlugin.clock = () -> T0;
        check(HeartbeatPlugin.tick().equals("started"), "an invalid time counts as none");
        waitIdle();
    }

    static void severalGoals() throws Exception {
        List<String> inputs = new ArrayList<>();
        String goals = "[{\"pasta\":\"blog\",\"active\":true,\"nextCycle\":\"2026-12-03T08:30\"},"
                + "{\"pasta\":\"viagem\",\"active\":true,\"nextCycle\":\"2026-12-03T08:00\"},"
                + "{\"pasta\":\"casa\",\"active\":false},"
                + "{\"pasta\":\"curso\",\"active\":true,\"nextCycle\":\"2026-12-04T08:00\"}]";
        stub(true, "{\"allowed\":true}", null);
        HeartbeatPlugin.invoker = (cap, in, t) -> {
            calls.add(cap);
            return switch (cap) {
                case "context.status"   -> reply("{\"result\":{\"goals\":" + goals + "}}");
                case "budget.authorize" -> reply("{\"result\":{\"allowed\":true}}");
                default -> { inputs.add(in.toString()); yield reply("{\"result\":\"cycle done\"}"); }
            };
        };
        HeartbeatPlugin.clock = () -> T0.plusHours(1);                     // 09:00: blog and viagem are due
        check(HeartbeatPlugin.tick().equals("started"), "one cycle");
        waitIdle();
        check(inputs.size() == 1 && inputs.get(0).contains("\"pasta\":\"viagem\""), "the most overdue first: " + inputs);
        check(HeartbeatPlugin.tick().equals("started"), "the next tick: the other due goal");
        waitIdle();
        check(inputs.get(1).contains("\"pasta\":\"blog\""), "then blog: " + inputs);
        check(HeartbeatPlugin.tick().equals("waiting"), "nothing else due (paused never, future waits)");
        check(inputs.size() == 2, "never the paused one nor the future one: " + inputs);
    }

    // ── Stubs ─────────────────────────────────────────────────────────────────

    /** context.status says goal.active; budget.authorize answers authResult (null = no answer). */
    static void stub(boolean goalActive, String authResult, CountDownLatch targetCalled) {
        stub(goalActive, authResult, targetCalled, null);
    }

    /** nextCycle: goal.nextCycle in the status (null = absent). Resets the clock and the last cycle. */
    static void stub(boolean goalActive, String authResult, CountDownLatch targetCalled, String nextCycle) {
        calls.clear();
        HeartbeatPlugin.lastStarted.clear();
        HeartbeatPlugin.clock = java.time.LocalDateTime::now;
        String goal = "{\"active\":" + goalActive + (nextCycle == null ? "" : ",\"nextCycle\":\"" + nextCycle + "\"") + "}";
        HeartbeatPlugin.invoker = (cap, in, t) -> {
            calls.add(cap);
            return switch (cap) {
                case "context.status"   -> reply("{\"result\":{\"goal\":" + goal + "}}");
                case "budget.authorize" -> authResult == null ? null : reply("{\"result\":" + authResult + "}");
                default -> { if (targetCalled != null) targetCalled.countDown(); yield reply("{\"result\":\"cycle done\"}"); }
            };
        };
    }

    static KernelClient.Reply reply(String payload) { return new KernelClient.Reply("capability.result", payload); }

    static void waitIdle() throws Exception {
        for (int i = 0; i < 100 && HeartbeatPlugin.inFlight.get(); i++) Thread.sleep(20);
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
