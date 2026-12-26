///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../projects/t-kiwi/system/vault/VaultSetup.java
//SOURCES ../kernel/Jbang.java

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * VaultSetupTests — the vault's setup step (system/vault/VaultSetup.java), run the way the platform's
 * Onboard runs it: a process in the plugin's folder with MK8_APP_DIR, MK8_VAULT_DIR and piped input.
 * What it stores must be what the running vault reads (VaultPlugin.loadFrom with its key).
 *
 *   jbang tests/VaultSetupTests.java      (from the MK8 root)
 */
public class VaultSetupTests {

    static int passed = 0, failed = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body body) {
        try { body.run(); System.out.println("  PASS  " + name); passed++; }
        catch (Throwable t) { System.out.println("  FAIL  " + name + " -> " + t); t.printStackTrace(System.out); failed++; }
    }
    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }

    static final Path VAULT_PLUGIN = Path.of("projects/t-kiwi/system/vault").toAbsolutePath();

    public static void main(String[] args) throws Exception {
        test("declared: every installed plugin's secrets, drafts and staging skipped", VaultSetupTests::declared);
        test("store: the vault reads what the step wrote; other secrets kept", VaultSetupTests::stores);
        test("--check: exit 1 naming who misses secrets, 0 when all are there", VaultSetupTests::checks);
        test("asking: a key shared by plugins is asked once; 'n' skips a plugin; nothing printed back", VaultSetupTests::asks);
        test("a secret already in the environment (the .env the Onboard passes on) is not asked again", VaultSetupTests::fromEnvironment);
        test("a plain key: --check does not ask, Enter keeps it, 'y' protects it and the secrets stay", VaultSetupTests::protects);
        test("the vault's plugin.json declares the step", VaultSetupTests::declaredInPluginJson);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static Path app() throws Exception {
        Path app = Files.createTempDirectory("vault-setup-app");
        plugin(app, "tools/mail", """
            {"id":"mail","type":"tool","secrets":[{"key":"SMTP_USER","prompt":"user"},{"key":"SMTP_PASS","prompt":"password"}]}""");
        plugin(app, "tools/watch", """
            {"id":"watch","type":"tool","secrets":[{"key":"SMTP_USER"},{"key":"SMTP_PASS"}]}""");
        plugin(app, "tools/search", """
            {"id":"search","type":"tool","secrets":[{"key":"SEARCH_KEY","prompt":"api key"},{"key":"WEB_LOGIN_*","prompt":"per site"}]}""");
        plugin(app, "workspace/draft", """
            {"id":"draft","type":"tool","secrets":[{"key":"DRAFT_KEY"}]}""");
        plugin(app, "tools/_staging-x", """
            {"id":"x","type":"tool","secrets":[{"key":"STAGED_KEY"}]}""");
        return app;
    }

    static void declared() throws Exception {
        var needs = VaultSetup.declared(app());
        check(needs.stream().map(VaultSetup.Need::pluginId).toList().equals(List.of("mail", "search", "watch")), "installed only: " + needs);
        check(needs.get(0).fields().get(1).prompt().equals("password"), "prompt read: " + needs.get(0));
        check(needs.get(2).fields().get(0).prompt().equals("value for SMTP_USER"), "default prompt: " + needs.get(2));
        check(needs.get(1).fields().size() == 1, "a family of keys (WEB_LOGIN_*) is not asked: " + needs.get(1));
    }

    static void stores() throws Exception {
        Path vault = Files.createTempDirectory("vault-setup-store");
        VaultSetup.store(vault, Map.of("OLD", "kept"));
        VaultSetup.store(vault, Map.of("NEW", "v1"));
        var live = VaultPlugin.loadFrom(vault.resolve("secrets.enc"), VaultPlugin.key(vault.resolve("vault.key")));
        check(live.equals(Map.of("OLD", "kept", "NEW", "v1")), "the vault reads both: " + live.keySet());
    }

    static void checks() throws Exception {
        Path app = app(), vault = Files.createTempDirectory("vault-setup-check");
        var r = run(app, vault, "", "--check");
        check(r.code == 1 && r.last.equals("missing for mail, search, watch (asked in the chat when first used)"), "missing: " + r);
        VaultSetup.store(vault, Map.of("SMTP_USER", "u", "SMTP_PASS", "p", "SEARCH_KEY", "k"));
        r = run(app, vault, "", "--check");
        check(r.code == 0 && r.last.equals("all 3 plugins have their secrets"), "ready: " + r);
    }

    static void asks() throws Exception {
        Path app = app(), vault = Files.createTempDirectory("vault-setup-ask");
        // mail: yes, user, pass · search: no · watch: nothing left to ask (same keys as mail)
        var r = run(app, vault, "y\nthe-user\ns3cr3t-pass\nn\n");
        check(r.code == 0, "exit 0: " + r);
        check(!r.out.contains("s3cr3t-pass") && !r.out.contains("the-user"), "never printed back");
        check(!r.out.contains("watch uses"), "a shared key is asked once: " + r.out);
        var live = VaultPlugin.loadFrom(vault.resolve("secrets.enc"), VaultPlugin.key(vault.resolve("vault.key")));
        check(live.equals(Map.of("SMTP_USER", "the-user", "SMTP_PASS", "s3cr3t-pass")), "stored: " + live.keySet());
    }

    static void fromEnvironment() throws Exception {
        Path app = app(), vault = Files.createTempDirectory("vault-setup-env");
        Map<String, String> env = Map.of("SEARCH_KEY", "from-dotenv");
        var r = run(app, vault, env, "", "--check");
        check(r.code == 1 && r.last.equals("missing for mail, watch (asked in the chat when first used)"), "search is set: " + r);
        r = run(app, vault, env, "n\n");                               // mail: no — search is never offered
        check(r.code == 0 && !r.out.contains("search uses") && r.out.contains("search: secrets already set"), "not asked again: " + r.out);
        check(!Files.isRegularFile(vault.resolve("secrets.enc")), "nothing copied into the vault");
    }

    static void protects() throws Exception {
        Path app = Files.createTempDirectory("vault-setup-none"), vault = Files.createTempDirectory("vault-setup-key"), key = vault.resolve("vault.key");
        byte[] k = new byte[32];
        VaultPlugin.RNG.nextBytes(k);
        String text = Base64.getEncoder().encodeToString(k);
        Files.writeString(key, text);
        VaultSetup.store(vault, Map.of("K", "v"));
        var r = run(app, vault, "", "--check");
        check(r.code == 0 && !r.out.contains("Protect it now?"), "--check only reads: " + r);
        r = run(app, vault, "\n");
        check(r.code == 0 && r.out.contains("Kept as it is") && Files.readString(key).equals(text), "Enter: no: " + r);
        r = run(app, vault, Map.of("KIWI_VAULT_KEY", text), "y\n");
        check(!r.out.contains("Protect it now?") && Files.readString(key).equals(text), "KIWI_VAULT_KEY in use: not asked: " + r);
        r = run(app, vault, "y\n");
        boolean store = VaultPlugin.WINDOWS || "1".equals(System.getenv("MK8_TEST_KEYSTORE"));
        if (!store && VaultPlugin.MAC) return;
        check(r.code == 0 && r.out.contains(store ? "vault.key is protected" : "kept as it is") && !r.out.contains(text), "answered y: " + r);
        check(Files.readString(key).startsWith(VaultPlugin.SCHEME + ":") == store, "the file says so");
        check(VaultPlugin.loadFrom(vault.resolve("secrets.enc"), VaultPlugin.key(key)).equals(Map.of("K", "v")), "the secrets stay");
    }

    static void declaredInPluginJson() throws Exception {
        var j = VaultSetup.MAPPER.readTree(VAULT_PLUGIN.resolve("plugin.json").toFile());
        check(j.path("setup").path("command").toString().equals("[\"jbang\",\"VaultSetup.java\"]"), "setup: " + j.path("setup"));
        check(Files.isRegularFile(VAULT_PLUGIN.resolve("VaultSetup.java")), "the script is in the plugin's folder");
    }

    record Run(int code, String out, String last) {}

    /** Runs the step as the Onboard does: in the plugin's folder, with the app and an isolated vault. */
    static Run run(Path app, Path vault, String input, String... flags) throws Exception {
        return run(app, vault, Map.of(), input, flags);
    }

    static Run run(Path app, Path vault, Map<String, String> env, String input, String... flags) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("jbang", "VaultSetup.java"));
        cmd.addAll(List.of(flags));
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd(cmd.toArray(String[]::new))).directory(VAULT_PLUGIN.toFile()).redirectErrorStream(true);
        pb.environment().put("MK8_APP_DIR", app.toString());
        pb.environment().put("MK8_VAULT_DIR", vault.toString());
        pb.environment().remove("KIWI_VAULT_KEY");
        List.of("SMTP_USER", "SMTP_PASS", "SEARCH_KEY").forEach(pb.environment()::remove);
        pb.environment().putAll(env);
        Process p = pb.start();
        try (var w = p.getOutputStream()) { w.write(input.getBytes(StandardCharsets.UTF_8)); }
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));   // a piped JVM writes natively
        int code = p.waitFor();
        String last = out.lines().filter(l -> !l.isBlank() && !l.startsWith("[jbang]") && !l.startsWith("WARNING:"))
                .reduce((a, b) -> b).orElse("").replaceFirst("^\\[\\d{4}-[^\\]]*\\]\\s*", "").strip();
        return new Run(code, out, last);
    }

    static void plugin(Path app, String rel, String json) throws Exception {
        Path d = app.resolve(rel);
        Files.createDirectories(d);
        Files.writeString(d.resolve("plugin.json"), json);
    }
}
