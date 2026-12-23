///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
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
        test("a principal's call reaches its provider stamped with who calls",     AccessTests::stamped);
        test("a principal field sent by a caller is removed",                      AccessTests::forgedRemoved);
        test("a revoked session may call nothing",                                 AccessTests::revoked);
        test("a person's session in a group is hers, reduced to the group's area", AccessTests::groupStamp);
        test("in a group: nothing guarded, strangers nobody, revoked revoked",      AccessTests::groupLimits);
        test("deny: a principal's denied tags are refused, with her note",         AccessTests::denyByTag);
        test("deny: tags from the manifests; in a group too; no session goes on",  AccessTests::denyFromManifests);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── tests ────────────────────────────────────────────────────────────────

    static void noProvider() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of());
        check(!refused(a, invoke("vault.set", "tg-77")), "goes on");
    }

    static void notGuardedOrNoSession() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        check(!refused(a, invoke("weather.now", "tg-77")), "not guarded");
        check(!refused(a, invoke("vault.set", null)), "no session (a plugin, a routine)");
    }

    static void failClosed() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        check(refused(a, invoke("vault.set", "tg-42")), "refused");
        check(bus.sent.size() == 1 && bus.sent.get(0).contains("not loaded"), "told why: " + bus.sent);
    }

    static void policyDecides() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(!refused(a, invoke("vault.set", "tg-42")), "the guarded principal goes on");
        check(refused(a, invoke("vault.set", "tg-77")), "the other is refused");
        JsonNode err = KernelEvent.MAPPER.readTree(bus.sent.get(0));
        check(err.path("type").asText().equals("capability.error") && err.path("correlationId").asText().equals("c1")
                && bus.to.get(0).equals("assistant"), "a capability.error to the caller: " + bus.sent);
    }

    static void resetSuffix() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(!refused(a, invoke("vault.set", "tg-42-1a2b3c4d")), "still ana's admin");
        check(refused(a, invoke("vault.set", "tg-420")), "tg-420 is not tg-42");
    }

    static void unknownSessions() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(refused(a, invoke("vault.set", "tg--100123")), "a group: refused by default");
        a.intercept(policy("acme", POLICY.replace("}]}", "}], \"unknownSessions\": \"allow\"}")), null);
        check(!refused(a, invoke("vault.set", "tg--100123")), "allowed when the policy says so");
    }

    static void impostor() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(a.intercept(policy("evil", "{\"principals\": [{\"id\": \"x\", \"guarded\": true, \"sessions\": [\"tg-77\"]}]}"), null),
                "dropped: no subscriber sees it");
        check(refused(a, invoke("vault.set", "tg-77")), "the impostor's policy changed nothing");
    }

    static void twoProviders() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme", "other"));
        check(bus.routed.stream().anyMatch(e -> e.contains("system.error") && e.contains("two access policy providers")), "reported: " + bus.routed);
        a.intercept(policy("acme", POLICY), null);
        check(refused(a, invoke("vault.set", "tg-42")), "neither believed: refused");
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
        check(refused(a, invoke("vault.set", "tg-77")), "guarded from the manifest");
        check(!refused(a, invoke("vault.has", "tg-77")), "the other capability is not");
    }

    static void stamped() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY), null);
        check(a.intercept(invoke("weather.now", "tg-77-1a2b3c4d"), null), "the original stops here");
        check(bus.routed.size() == 1, "a stamped copy is re-routed: " + bus.routed);
        KernelEvent copy = KernelEvent.MAPPER.readValue(bus.routed.get(0), KernelEvent.class);
        JsonNode who = KernelEvent.MAPPER.readTree(copy.payload()).path("principal");
        check(who.path("id").asText().equals("ana") && who.path("home").asText().equals("ana")
                && who.path("areas").toString().equals("[\"ana\",\"familia\"]") && !who.has("sessions") && !who.has("accounts"),
                "who calls, without her accounts or sessions: " + who);
        check(copy.correlationId().equals("c1") && copy.sessionId().equals("tg-77-1a2b3c4d") && copy.source().equals("assistant"),
                "same correlation, session and source: " + copy);
        check(!a.intercept(copy, null), "its second pass goes straight on");
        check(!a.intercept(invoke("weather.now", null), null), "no session: nothing to stamp");
        check(a.intercept(invoke("weather.now", "tg--100123"), null)
                && KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readValue(bus.routed.get(1), KernelEvent.class).payload()).path("principal").isEmpty(),
                "nobody's session: an empty stamp (the policy knows nobody there): " + bus.routed);
    }

    static void forgedRemoved() throws Exception {
        var a = interceptor(Set.of(), Set.of());                                      // even with no policy at all
        KernelEvent forged = KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.x\",\"input\":{},\"principal\":{\"id\":\"dono\",\"guarded\":true}}", "evil", "c9", "tg-77");
        check(a.intercept(forged, null) && bus.routed.size() == 1, "re-routed without it");
        check(!bus.routed.get(0).contains("dono"), "the forged principal is gone: " + bus.routed);
    }

    static void revoked() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", POLICY.replace("}]}", "}], \"revokedSessions\": [\"tg-88\"]}")), null);
        check(refused(a, invoke("weather.now", "tg-88-1a2b")), "not even an ordinary call");
        check(bus.sent.get(0).contains("no longer has access"), "told why: " + bus.sent);
        check(!refused(a, invoke("weather.now", null)), "a call with no session is not a revoked one");
    }

    static String groups() { return POLICY.replace("}]}", "}], \"groups\": [{\"session\": \"tg--100123\", \"area\": \"familia\"},"
            + " {\"session\": \"tg--100999\", \"area\": \"obra\"}], \"revokedSessions\": [\"tg-88\"]}"); }

    static JsonNode stampOf(AccessInterceptor a, String session) throws Exception {
        int n = bus.routed.size();
        a.intercept(invoke("weather.now", session), null);
        if (bus.routed.size() == n) return null;
        return KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readValue(bus.routed.get(n), KernelEvent.class).payload()).path("principal");
    }

    static void groupStamp() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", groups()), null);
        JsonNode ana = stampOf(a, "tg--100123:77");
        check(ana.path("id").asText().equals("ana") && ana.path("home").asText().equals("familia")
                && ana.path("areas").toString().equals("[\"familia\"]") && ana.path("shared").asBoolean()
                && !ana.path("notices").asBoolean(), "Ana in the family group, only the group's area: " + ana);
        check(stampOf(a, "tg--100123:77-ab12").path("id").asText().equals("ana"), "after her /reset in the group");
        check(stampOf(a, "tg-77").path("areas").toString().equals("[\"ana\",\"familia\"]"), "in private, her own areas as before");
        check(stampOf(a, "tg--100555:77").isEmpty(), "a group tied to no area: nobody");
        check(stampOf(a, "tg--100123").isEmpty(), "the group's own session: nobody");
    }

    static void groupLimits() throws Exception {
        var a = interceptor(Set.of("vault.set"), Set.of("acme"));
        a.intercept(policy("acme", groups()), null);
        check(refused(a, invoke("vault.set", "tg--100123:42")), "not even the admin calls a guarded capability in a group");
        check(!refused(a, invoke("vault.set", "tg-42")), "he does in private");
        check(stampOf(a, "tg--100999:77").isEmpty(), "Ana in a group of a space she is not in: nobody");
        check(stampOf(a, "tg--100123:55").isEmpty(), "a stranger in the group: nobody");
        check(refused(a, invoke("weather.now", "tg--100123:88")), "a removed person is revoked in groups too");
    }

    static String child() { return POLICY.replace("}]}", "},\n  {\"id\": \"bia\", \"guarded\": false, \"sessions\": [\"tg-99\"], \"home\": \"bia\","
            + " \"areas\": [\"bia\", \"familia\"], \"deny\": [\"external\"], \"denyNote\": \"peça para Ana\"}]}"); }

    static void denyByTag() throws Exception {
        var a = interceptor(Set.of(), Set.of("acme"));
        a.configureTags(Map.of("email.send", Set.of("tool", "email", "external"), "search.query", Set.of("web")));
        a.intercept(policy("acme", child()), null);
        check(refused(a, invoke("email.send", "tg-99")), "Bia may not send e-mail");
        check(bus.sent.get(bus.sent.size() - 1).contains("not allowed for 'bia' (external)")
                && bus.sent.get(bus.sent.size() - 1).contains("peça para Ana"), "with why and her note: " + bus.sent);
        check(!refused(a, invoke("search.query", "tg-99-ab12")), "what she is not denied goes on");
        check(!refused(a, invoke("email.send", "tg-77")), "Ana may");
        check(!refused(a, invoke("email.send", null)), "no conversation (a routine): goes on");
        check(stampOf(a, "tg-99").path("deny").get(0).asText().equals("external"), "her stamp carries it");
    }

    static void denyFromManifests() throws Exception {
        Path root = Files.createTempDirectory("mk8deny");
        Files.createDirectories(root.resolve("system/acme"));
        Files.createDirectories(root.resolve("tools/mail"));
        Files.writeString(root.resolve("system/acme/plugin.json"), "{\"id\": \"acme\", \"accessPolicy\": true, \"capabilities\": []}");
        Files.writeString(root.resolve("tools/mail/plugin.json"),
                "{\"id\": \"mail\", \"capabilities\": [{\"name\": \"mail.send\", \"tags\": [\"email\", \"external\"]}, {\"name\": \"mail.read\", \"tags\": [\"email\"]}]}");
        bus = new Bus();
        var a = new AccessInterceptor(bus, new KernelConfig(root, null));
        a.onStart();
        a.intercept(policy("acme", child().replace("}]}", "}], \"groups\": [{\"session\": \"tg--100123\", \"area\": \"familia\"}]}")), null);
        check(refused(a, invoke("mail.send", "tg-99")), "tagged external in its manifest");
        check(!refused(a, invoke("mail.read", "tg-99")), "reading is not");
        check(refused(a, invoke("mail.send", "tg--100123:99")), "in the family group too");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** True when the interceptor answered the call with a refusal (a stamped call is not refused). */
    static boolean refused(AccessInterceptor a, KernelEvent ev) throws Exception {
        int before = bus.sent.size();
        a.intercept(ev, null);
        return bus.sent.size() > before;
    }

    static final String POLICY = """
            {"version": 1, "principals": [
              {"id": "admin", "guarded": true,  "sessions": ["tg-42", "console-local"], "home": "admin", "areas": ["admin", "familia"]},
              {"id": "ana",   "guarded": false, "sessions": ["tg-77"], "accounts": ["telegram:77"], "home": "ana", "areas": ["ana", "familia"]}]}""";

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
