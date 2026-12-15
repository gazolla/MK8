///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/Kernel.java
//SOURCES ../kernel/interceptors/access/AccessInterceptor.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * AccessTests — the kernel's AccessInterceptor alone (docs/kiwi/family-f1-redesenho.md §4.1).
 *
 * Run from the repository root:   jbang tests/AccessTests.java
 *
 * No plugin, no family: a fake bus, hand-made manifests and a made-up policy provider ("acme"), so
 * the interceptor is shown to depend on nothing but its generic contracts.
 */
public class AccessTests {

    static int passed = 0, failed = 0;

    public static void main(String[] args) throws Exception {
        test("no provider installed: a guarded capability goes on, as always",   AccessTests::noProvider);
        test("not guarded, or no session: goes on",                               AccessTests::notGuardedOrNoSession);
        test("provider installed, no policy yet: refused (fail-closed)",          AccessTests::failClosed);
        test("the policy decides: guarded principal yes, other no",               AccessTests::policyDecides);
        test("a session after /reset is the same principal",                      AccessTests::resetSuffix);
        test("unknown session: refused by default, allowed when the policy says", AccessTests::unknownSessions);
        test("a policy from anyone but the provider is dropped",                  AccessTests::impostor);
        test("two providers: neither is believed, and it is reported",            AccessTests::twoProviders);
        test("the provider's policy goes on to its subscribers",                  AccessTests::policyNotConsumed);
        test("guarded and accessPolicy come from the manifests on disk",          AccessTests::fromManifests);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── tests ────────────────────────────────────────────────────────────────

    static void noProvider() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of());
        check(!a.intercept(invoke("vault.set", "tg-77"), null), "goes on");
    }

    static void notGuardedOrNoSession() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        check(!a.intercept(invoke("weather.now", "tg-77"), null), "not guarded");
        check(!a.intercept(invoke("vault.set", null), null), "no session (a plugin, a routine)");
    }

    static void failClosed() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        check(a.intercept(invoke("vault.set", "tg-42"), null), "refused");
        check(bus.sent.size() == 1 && bus.sent.get(0).contains("not loaded"), "told why: " + bus.sent);
    }

    static void policyDecides() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(!a.intercept(invoke("vault.set", "tg-42"), null), "the guarded principal goes on");
        check(a.intercept(invoke("vault.set", "tg-77"), null), "the other is refused");
        JsonNode err = KernelEvent.MAPPER.readTree(bus.sent.get(0));
        check(err.path("type").asText().equals("capability.error") && err.path("correlationId").asText().equals("c1")
                && bus.to.get(0).equals("assistant"), "a capability.error to the caller: " + bus.sent);
    }

    static void resetSuffix() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(!a.intercept(invoke("vault.set", "tg-42-1a2b3c4d"), null), "still ana's admin");
        check(a.intercept(invoke("vault.set", "tg-420"), null), "tg-420 is not tg-42");
    }

    static void unknownSessions() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(a.intercept(invoke("vault.set", "tg--100123"), null), "a group: refused by default");
        a.intercept(policy("acme", POLICY.replace("}]}", "}], \"unknownSessions\": \"allow\"}")), null);
        check(!a.intercept(invoke("vault.set", "tg--100123"), null), "allowed when the policy says so");
    }

    static void impostor() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(a.intercept(policy("evil", "{\"principals\": [{\"id\": \"x\", \"guarded\": true, \"sessions\": [\"tg-77\"]}]}"), null),
                "dropped: no subscriber sees it");
        check(a.intercept(invoke("vault.set", "tg-77"), null), "the impostor's policy changed nothing");
    }

    static void twoProviders() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme", "other"));
        check(bus.routed.stream().anyMatch(e -> e.contains("system.error") && e.contains("two access policy providers")), "reported: " + bus.routed);
        a.intercept(policy("acme", POLICY), null);
        check(a.intercept(invoke("vault.set", "tg-42"), null), "neither believed: refused");
    }

    static void policyNotConsumed() throws Exception {
        var a = interceptor(Set.of(), Set.of("acme"));
        check(!a.intercept(policy("acme", POLICY), null), "subscribers still get it");
    }

    static void fromManifests() throws Exception {
        Path root = Files.createTempDirectory("mk8access");
        Files.createDirectories(root.resolve("system/acme"));
        Files.createDirectories(root.resolve("system/safe"));
        Files.writeString(root.resolve("system/acme/plugin.json"), "{\"id\": \"acme\", \"accessPolicy\": true, \"capabilities\": []}");
        Files.writeString(root.resolve("system/safe/plugin.json"),
                "{\"id\": \"safe\", \"capabilities\": [{\"name\": \"vault.set\", \"guarded\": true}, {\"name\": \"vault.has\"}]}");
        bus = new Bus();
        var a = new AccessInterceptor(bus, new KernelConfig(root, null));
        a.onStart();
        a.intercept(policy("acme", POLICY), null);
        check(a.intercept(invoke("vault.set", "tg-77"), null), "guarded from the manifest");
        check(!a.intercept(invoke("vault.has", "tg-77"), null), "the other capability is not");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    static final String POLICY = """
            {"version": 1, "principals": [
              {"id": "admin", "guarded": true,  "sessions": ["tg-42", "console-local"]},
              {"id": "ana",   "guarded": false, "sessions": ["tg-77"]}]}""";

    static final class Bus implements KernelBus {
        final List<String> sent = new ArrayList<>(), to = new ArrayList<>(), routed = new ArrayList<>();
        @Override public void sendTo(String pluginId, String json) { to.add(pluginId); sent.add(json); }
        @Override public void route(KernelEvent event) throws Exception { routed.add(KernelEvent.MAPPER.writeValueAsString(event)); }
        @Override public void addPendingRoute(String corrId, String sourcePluginId) {}
        @Override public String removePendingRoute(String corrId) { return null; }
    }

    static Bus bus;

    static AccessInterceptor interceptor(Set<String> guarded, Set<String> providers) {
        bus = new Bus();
        var a = new AccessInterceptor(bus, null);
        a.configure(guarded, providers);
        return a;
    }

    static KernelEvent invoke(String cap, String session) {
        String payload = "{\"name\":\"" + cap + "\",\"input\":{}}";
        return KernelEvent.withCorrelation("capability.invoke", payload, "assistant", "c1", session);
    }

    static KernelEvent policy(String from, String body) { return KernelEvent.of("access.policy", body, from); }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}
