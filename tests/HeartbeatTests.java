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

    // ── Stubs ─────────────────────────────────────────────────────────────────

    /** context.status says goal.active; budget.authorize answers authResult (null = no answer). */
    static void stub(boolean goalActive, String authResult, CountDownLatch targetCalled) {
        calls.clear();
        HeartbeatPlugin.invoker = (cap, in, t) -> {
            calls.add(cap);
            return switch (cap) {
                case "context.status"   -> reply("{\"result\":{\"goal\":{\"active\":" + goalActive + "}}}");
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
