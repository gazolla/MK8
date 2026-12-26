///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../projects/t-kiwi/system/vault/VaultPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * VaultTests — whose key a request means (docs/kiwi/family-f5-plano.md), without the family: the
 * vault alone, called as the kernel delivers it, with or without a "principal" stamp. The family's
 * own cases (V16, V18–V21, through the real AccessInterceptor) are in FamilyTests.
 * The key's own cases use the system's store: always on Windows; on macOS and Linux only with
 * MK8_TEST_KEYSTORE=1 (a disposable machine: it writes to the Keychain or the Secret Service).
 * Run from the repository root: jbang tests/VaultTests.java
 */
public class VaultTests {

    static int passed = 0, failed = 0;
    static final Path KIWI = Path.of("projects/t-kiwi");
    static final String MAIL = "email-sender-tool.client-1a2b3c4d";

    public static void main(String[] args) {
        test("no stamp: one key per name, as before (set, get, has, request)", VaultTests::asBefore);
        test("the primary keeps the bare name; another person gets KEY@id",   VaultTests::names);
        test("a group (shared) never reaches a personal key",                  VaultTests::group);
        test("a name with '@' is refused everywhere",                          VaultTests::noAt);
        test("only a plugin that declared the key reads it",                   VaultTests::declared);
        test("a request carries the manifest's help",                          VaultTests::help);
        test("['pessoal','casa']: hers, else the house's",                     VaultTests::fallback);
        test("a family of keys by prefix: never another's key, never every key", VaultTests::prefix);
        test("take: read once, then gone; only a declared key", VaultTests::take);
        test("a plain key keeps opening, and its file is not touched",         VaultTests::plainKept);
        test("a new key: protected on Windows, plain elsewhere; reopened",     VaultTests::newKey);
        test("a protected key opens the same secrets",                         VaultTests::protectedKey);
        test("a key the system refuses: a clear error, never a new key",       VaultTests::refusedKey);
        test("a failed protection leaves the key file as it was",              VaultTests::failedProtection);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Harness ──────────────────────────────────────────────────────────────

    static void fresh() throws Exception {
        Path v = Files.createTempDirectory("mk8vault");
        VaultPlugin.SECRETS_FILE = v.resolve("secrets.enc");
        VaultPlugin.KEY_FILE = v.resolve("vault.key");
        Accounts.root = KIWI;
    }

    static ByteArrayOutputStream bus;

    /** The vault's reply to op(input) from source, with the stamp who (null: none). */
    static JsonNode call(String op, String input, String source, String who) throws Exception {
        String payload = "{\"name\":\"" + op + "\",\"input\":" + input + (who == null ? "" : ",\"principal\":" + who) + "}";
        bus = new ByteArrayOutputStream();
        VaultPlugin.handle(KernelEvent.MAPPER.writeValueAsString(
                KernelEvent.withCorrelation("capability.system." + op, payload, source, "c1", "s-1")), bus);
        for (JsonNode e : events(bus))
            if (e.path("type").asText().startsWith("capability.result") || e.path("type").asText().startsWith("capability.error")) return e;
        throw new AssertionError("no reply");
    }

    static List<JsonNode> events(ByteArrayOutputStream out) throws Exception {
        List<JsonNode> list = new ArrayList<>();
        var in = new ByteArrayInputStream(out.toByteArray());
        String f;
        while ((f = KernelEvent.readFrame(in)) != null) list.add(KernelEvent.MAPPER.readTree(f));
        return list;
    }

    static JsonNode payload(JsonNode ev) throws Exception { return KernelEvent.MAPPER.readTree(ev.path("payload").asText()); }
    static boolean ok(JsonNode r) { return r.path("type").asText().equals("capability.result"); }
    static String result(JsonNode r) throws Exception { return payload(r).path("result").asText(); }
    static String reason(JsonNode r) throws Exception { return payload(r).path("reason").asText(); }

    static JsonNode set(String key, String value, String who) throws Exception {
        return call("secret.set", "{\"key\":\"" + key + "\",\"value\":\"" + value + "\"}", "telegram", who);
    }
    static JsonNode get(String key, String source, String who) throws Exception {
        return call("secret.get", "{\"key\":\"" + key + "\"}", source, who);
    }
    static Map<String, String> stored() throws Exception {
        return VaultPlugin.loadFrom(VaultPlugin.SECRETS_FILE, VaultPlugin.key(VaultPlugin.KEY_FILE));
    }

    static final String OWNER = "{\"id\":\"dono\",\"primary\":true,\"guarded\":true}";
    static final String ANA = "{\"id\":\"ana\",\"guarded\":false}";
    static final String ANA_IN_GROUP = "{\"id\":\"ana\",\"guarded\":false,\"shared\":true,\"home\":\"familia\"}";

    // ── Tests ────────────────────────────────────────────────────────────────

    static void asBefore() throws Exception {
        fresh();
        check(ok(set("EMAIL_SMTP_PASSWORD", "p", null)) && ok(set("BRAVE_API_KEY", "b", null)), "stored without a stamp");
        check(stored().keySet().equals(java.util.Set.of("EMAIL_SMTP_PASSWORD", "BRAVE_API_KEY")), "bare names: " + stored().keySet());
        check(result(get("EMAIL_SMTP_PASSWORD", MAIL, null)).equals("p"), "the personal key reads as before");
        check(result(call("secret.has", "{\"key\":\"EMAIL_SMTP_PASSWORD\"}", MAIL, null)).equals("true"), "has");
        check(ok(call("secret.request", "{\"key\":\"BRAVE_API_KEY\",\"prompt\":\"?\"}", "assistant", null)), "a house key may be asked");
        check(reason(get("TELEGRAM_BOT_TOKEN", "telegram", null)).startsWith("no secret: TELEGRAM_BOT_TOKEN"), "a miss says so, as before");
    }

    static void names() throws Exception {
        fresh();
        set("EMAIL_SMTP_PASSWORD", "dono", OWNER);
        set("EMAIL_SMTP_PASSWORD", "ana", ANA);
        check(stored().keySet().equals(java.util.Set.of("EMAIL_SMTP_PASSWORD", "EMAIL_SMTP_PASSWORD@ana")), "names: " + stored().keySet());
        check(result(get("EMAIL_SMTP_PASSWORD", MAIL, OWNER)).equals("dono") && result(get("EMAIL_SMTP_PASSWORD", MAIL, ANA)).equals("ana"), "each hers");
    }

    static void group() throws Exception {
        fresh();
        set("EMAIL_SMTP_PASSWORD", "ana", ANA);
        check(!ok(get("EMAIL_SMTP_PASSWORD", MAIL, ANA_IN_GROUP)), "not read in the group");
        check(!ok(set("EMAIL_SMTP_PASSWORD", "x", ANA_IN_GROUP)), "not set in the group");
        check(!ok(call("secret.connections", "{}", "assistant", ANA_IN_GROUP)), "connections are private");
        check(!ok(call("secret.forget", "{\"plugin\":\"gmail\"}", "assistant", ANA_IN_GROUP)), "no disconnect from the group");
        check("ana".equals(stored().get("EMAIL_SMTP_PASSWORD@ana")), "hers untouched");
    }

    static void noAt() throws Exception {
        fresh();
        for (String op : List.of("secret.get", "secret.has", "secret.set", "secret.request"))
            check(!ok(call(op, "{\"key\":\"EMAIL_SMTP_PASSWORD@ana\",\"value\":\"x\",\"prompt\":\"?\"}", MAIL, null)), op + " refused");
        check(stored().isEmpty(), "nothing stored");
    }

    static void declared() throws Exception {
        fresh();
        set("BRAVE_API_KEY", "b", null);
        check(ok(get("BRAVE_API_KEY", "tool-search.client-9f8e7d6c", null)), "the search tool declared it");
        check(ok(get("BRAVE_API_KEY", "tool-search", null)), "also on its own connection");
        check(reason(get("BRAVE_API_KEY", MAIL, null)).contains("did not declare"), "the e-mail tool did not");
        check(!ok(get("BRAVE_API_KEY", "nobody.client-1", null)), "nor a plugin that is not installed");
    }

    static void help() throws Exception {
        fresh();
        check(ok(call("secret.request", "{\"key\":\"EMAIL_SMTP_PASSWORD\",\"prompt\":\"Senha de app:\"}", "assistant", ANA)), "asked");
        JsonNode elicit = null;
        for (JsonNode e : events(bus)) if (e.path("type").asText().equals("secret.elicit")) elicit = e;
        String prompt = payload(elicit).path("prompt").asText();
        check(prompt.startsWith("Senha de app:") && prompt.contains("apppasswords"), "prompt + help: " + prompt);
    }

    static void prefix() throws Exception {
        fresh();
        Path apps = Files.createTempDirectory("mk8prefix");
        for (String[] m : new String[][]{
                {"web",    "{\"id\":\"web\",\"secrets\":[{\"key\":\"WEB_LOGIN_*\"}]}"},
                {"bank",   "{\"id\":\"bank\",\"secrets\":[{\"key\":\"WEB_LOGIN_BANK_PASS\"}]}"},
                {"greedy", "{\"id\":\"greedy\",\"secrets\":[{\"key\":\"*\"},{\"key\":\"A_*\"},{\"key\":\"web_login_*\"}]}"}}) {
            Files.createDirectories(apps.resolve("tools/" + m[0]));
            Files.writeString(apps.resolve("tools/" + m[0] + "/plugin.json"), m[1]);
        }
        Accounts.root = apps;
        set("WEB_LOGIN_EXAMPLE_COM_PASS", "p1", null);
        set("WEB_LOGIN_BANK_PASS", "p2", null);
        set("A_KEY", "a", null);
        check(result(get("WEB_LOGIN_EXAMPLE_COM_PASS", "web.client-1", null)).equals("p1"), "its family");
        check(reason(get("WEB_LOGIN_BANK_PASS", "web.client-1", null)).contains("did not declare"), "never a key another plugin declared");
        check(ok(get("WEB_LOGIN_BANK_PASS", "bank.client-1", null)), "the one that declared it reads it");
        check(!ok(get("A_KEY", "greedy.client-1", null)) && !ok(get("WEB_LOGIN_EXAMPLE_COM_PASS", "greedy.client-1", null)),
                "\"*\", a short prefix and lower case claim nothing");
        check(!ok(get("WEB_LOGIN_", "web.client-1", null)), "the prefix alone is not a key of the family");
    }

    static void take() throws Exception {
        fresh();
        Path apps = Files.createTempDirectory("mk8take");
        Files.createDirectories(apps.resolve("tools/web"));
        Files.writeString(apps.resolve("tools/web/plugin.json"), "{\"id\":\"web\",\"secrets\":[{\"key\":\"WEB_LOGIN_*\"}]}");
        Accounts.root = apps;
        set("WEB_LOGIN_EXAMPLE_COM_CODE", "123456", null);
        set("WEB_LOGIN_EXAMPLE_COM_PASS", "p", null);
        check(result(call("secret.take", "{\"key\":\"WEB_LOGIN_EXAMPLE_COM_CODE\"}", "web.client-1", null)).equals("123456"), "taken");
        check(!stored().containsKey("WEB_LOGIN_EXAMPLE_COM_CODE") && stored().containsKey("WEB_LOGIN_EXAMPLE_COM_PASS"), "gone; the rest stays: " + stored().keySet());
        check(reason(call("secret.take", "{\"key\":\"WEB_LOGIN_EXAMPLE_COM_CODE\"}", "web.client-1", null)).startsWith("no secret"), "used once");
        set("WEB_LOGIN_EXAMPLE_COM_CODE", "999", null);
        check(reason(call("secret.take", "{\"key\":\"WEB_LOGIN_EXAMPLE_COM_CODE\"}", MAIL, null)).contains("did not declare"), "another plugin cannot");
        check(stored().containsKey("WEB_LOGIN_EXAMPLE_COM_CODE"), "and nothing was deleted");
        check(result(call("secret.take", "{\"key\":\"WEB_LOGIN_EXAMPLE_COM_CODE\"}", "web.client-1", null)).equals("999")
                && !stored().containsKey("WEB_LOGIN_EXAMPLE_COM_CODE"), "the declaring plugin still takes it");
    }

    static void fallback() throws Exception {
        fresh();
        Path apps = Files.createTempDirectory("mk8accts");
        Files.createDirectories(apps.resolve("tools/t"));
        Files.writeString(apps.resolve("tools/t/plugin.json"),
                "{\"id\":\"t\",\"secrets\":[{\"key\":\"K\",\"account\":[\"pessoal\",\"casa\"]}]}");
        Accounts.root = apps;
        set("K", "house", null);
        check(result(get("K", "t.client-1", ANA)).equals("house"), "Ana without hers: the house's");
        set("K", "ana", ANA);
        check(result(get("K", "t.client-1", ANA)).equals("ana"), "with hers: hers");
        check(stored().keySet().equals(java.util.Set.of("K", "K@ana")), "both kept: " + stored().keySet());
    }

    static final boolean KEYSTORE = VaultPlugin.WINDOWS || "1".equals(System.getenv("MK8_TEST_KEYSTORE"));

    static String keyText() throws Exception { return Files.readString(VaultPlugin.KEY_FILE); }

    /** A vault as the versions before 1.6.0 left it: the key in plain text, one secret. */
    static String plainVault() throws Exception {
        fresh();
        byte[] k = new byte[32];
        VaultPlugin.RNG.nextBytes(k);
        String text = java.util.Base64.getEncoder().encodeToString(k);
        Files.writeString(VaultPlugin.KEY_FILE, text);
        check(ok(set("BRAVE_API_KEY", "b", null)), "stored");
        return text;
    }

    static void plainKept() throws Exception {
        String text = plainVault();
        check(VaultPlugin.plainKey(VaultPlugin.KEY_FILE), "seen as plain");
        check(result(get("BRAVE_API_KEY", "tool-search", null)).equals("b") && keyText().equals(text), "opens, untouched");
    }

    static void newKey() throws Exception {
        fresh();
        set("BRAVE_API_KEY", "b", null);
        check(keyText().startsWith("dpapi:") == VaultPlugin.WINDOWS && VaultPlugin.plainKey(VaultPlugin.KEY_FILE) != VaultPlugin.WINDOWS, "as the system allows");
        check(stored().equals(Map.of("BRAVE_API_KEY", "b")), "reopened from the file");
    }

    static void protectedKey() throws Exception {
        if (!KEYSTORE) { System.out.println("  SKIP  no key store here (MK8_TEST_KEYSTORE)"); return; }
        String text = plainVault();
        VaultPlugin.protectKey(VaultPlugin.KEY_FILE);
        check(keyText().startsWith(VaultPlugin.SCHEME + ":") && !keyText().contains(text), "the key left the file");
        check(result(get("BRAVE_API_KEY", "tool-search", null)).equals("b"), "same secrets");
        check(ok(set("BRAVE_API_KEY", "b2", null)) && result(get("BRAVE_API_KEY", "tool-search", null)).equals("b2"), "still writes");
    }

    static void refusedKey() throws Exception {
        plainVault();
        byte[] before = Files.readAllBytes(VaultPlugin.SECRETS_FILE);
        for (String bad : List.of(VaultPlugin.SCHEME + ":" + java.util.UUID.randomUUID(), VaultPlugin.SCHEME + ":AAAA", "other:AAAA")) {
            Files.writeString(VaultPlugin.KEY_FILE, bad);
            for (JsonNode r : List.of(get("BRAVE_API_KEY", "tool-search", null), set("BRAVE_API_KEY", "x", null)))
                check(!ok(r) && reason(r).contains("computer account that protected it"), bad + ": " + reason(r));
            check(keyText().equals(bad) && java.util.Arrays.equals(before, Files.readAllBytes(VaultPlugin.SECRETS_FILE)), "nothing replaced");
        }
    }

    static void failedProtection() throws Exception {
        plainVault();
        Files.writeString(VaultPlugin.KEY_FILE, "not a key");
        boolean refused = false;
        try { VaultPlugin.protectKey(VaultPlugin.KEY_FILE); } catch (Exception e) { refused = true; }
        check(refused && keyText().equals("not a key"), "unreadable key left alone");
        if (KEYSTORE || VaultPlugin.MAC) return;
        String text = plainVault();                                 // Linux with no Secret Service
        refused = false;
        try { VaultPlugin.protectKey(VaultPlugin.KEY_FILE); } catch (Exception e) { refused = true; }
        check(refused && keyText().equals(text) && stored().containsKey("BRAVE_API_KEY"), "no store: still plain, still opens");
    }

    // ── Plumbing ─────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " — " + t.getMessage()); }
    }

    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}
