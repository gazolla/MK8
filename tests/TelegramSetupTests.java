///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//SOURCES ../projects/t-kiwi/system/telegram/TelegramSetup.java

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TelegramSetupTests — the Telegram gateway's setup step (system/telegram/TelegramSetup.java) and the
 * .env update it saves with (BootHelper.updateDotEnv). Telegram is a local fake server; no real bot.
 *
 *   jbang tests/TelegramSetupTests.java      (from the MK8 root)
 */
public class TelegramSetupTests {

    static int passed = 0, failed = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body body) {
        try { body.run(); System.out.println("  PASS  " + name); passed++; }
        catch (Throwable t) { System.out.println("  FAIL  " + name + " -> " + t); t.printStackTrace(System.out); failed++; }
    }
    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }

    static final Path TELEGRAM = Path.of("projects/t-kiwi/system/telegram").toAbsolutePath();

    public static void main(String[] args) throws Exception {
        test("updateDotEnv: replaced in place, new at the end, blank removes, comments kept, quoted", TelegramSetupTests::updateDotEnv);
        test("botName: @username for a good token, null when refused", TelegramSetupTests::botName);
        test("captureChatId: older messages skipped, the first new one's chat id", TelegramSetupTests::capture);
        test("--check without a token: exit 1, the gateway stays idle", TelegramSetupTests::checkWithoutToken);
        test("'-' clears token and allowed users, the rest of .env kept; nothing printed back", TelegramSetupTests::clears);
        test("the plugin.json declares the step and the variables it asks", TelegramSetupTests::declared);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void updateDotEnv() throws Exception {
        Path env = Files.createTempDirectory("tg-env").resolve(".env");
        Files.writeString(env, "# keys\nA=1\nTELEGRAM_BOT_TOKEN=old\n# TELEGRAM_ALLOWED_USERS=example\nB=2\n");
        BootHelper.updateDotEnv(env, mapOf("TELEGRAM_BOT_TOKEN", "new token", "TELEGRAM_ALLOWED_USERS", "42", "B", null));
        List<String> lines = Files.readAllLines(env);
        check(lines.equals(List.of("# keys", "A=1", "TELEGRAM_BOT_TOKEN=\"new token\"", "# TELEGRAM_ALLOWED_USERS=example", "TELEGRAM_ALLOWED_USERS=42")), "lines: " + lines);
        check(BootHelper.parseDotEnv(env).equals(Map.of("A", "1", "TELEGRAM_BOT_TOKEN", "new token", "TELEGRAM_ALLOWED_USERS", "42")), "reads back");
        for (String v : List.of("C:\\my data\\kiwi", "C:\\data", "say \"hi\" #1", "\"quoted\"", "it's", "'single'", "ends with \\ ".strip())) {
            BootHelper.updateDotEnv(env, Map.of("A", v));
            check(v.equals(BootHelper.parseDotEnv(env).get("A")), "comes back as it was saved: " + v + " -> " + BootHelper.parseDotEnv(env).get("A"));
        }
        try { BootHelper.updateDotEnv(env, Map.of("not ok", "x")); check(false, "a bad name is refused"); }
        catch (IllegalArgumentException expected) {}
    }

    static void botName() throws Exception {
        try (var tg = fake(Map.of("/botGOOD/getMe", "{\"ok\":true,\"result\":{\"username\":\"KiwiTestBot\"}}"))) {
            check("KiwiTestBot".equals(TelegramSetup.botName("GOOD")), "good token");
            check(TelegramSetup.botName("BAD") == null, "refused token");
        }
    }

    static void capture() throws Exception {
        AtomicInteger polls = new AtomicInteger();
        Map<String, String> routes = new HashMap<>();
        routes.put("/botT/getUpdates?limit=100&timeout=0", "{\"ok\":true,\"result\":[{\"update_id\":7,\"message\":{\"chat\":{\"id\":111}}}]}");
        try (var tg = fake(routes, path -> {
                if (!path.startsWith("/botT/getUpdates?timeout=5&offset=")) return null;
                check(path.endsWith("offset=8"), "starts after the old message: " + path);
                return polls.incrementAndGet() == 1 ? "{\"ok\":true,\"result\":[]}"
                        : "{\"ok\":true,\"result\":[{\"update_id\":8,\"message\":{\"chat\":{\"id\":222}}}]}";
            })) {
            check("222".equals(TelegramSetup.captureChatId("T", 20)), "the new message's chat");
        }
    }

    static void checkWithoutToken() throws Exception {
        var r = run(Files.createTempDirectory("tg-check"), "", Map.of(), "--check");
        check(r.code == 1 && r.last.equals("not set up — the Telegram gateway stays idle"), "result: " + r);
    }

    static void clears() throws Exception {
        Path app = Files.createTempDirectory("tg-clear");
        Files.writeString(app.resolve(".env"), "OTHER=keep\nTELEGRAM_BOT_TOKEN=123456:SECRETTOKEN\nTELEGRAM_ALLOWED_USERS=42\n");
        var r = run(app, "-\n", Map.of("TELEGRAM_BOT_TOKEN", "123456:SECRETTOKEN", "TELEGRAM_ALLOWED_USERS", "42"));
        check(r.code == 0 && r.out.contains("Telegram cleared"), "result: " + r);
        check(!r.out.contains("SECRETTOKEN"), "the token is never printed (masked in the prompt)");
        check(BootHelper.parseDotEnv(app.resolve(".env")).equals(Map.of("OTHER", "keep")), "only Telegram's lines removed");
    }

    static void declared() throws Exception {
        var setup = TelegramSetup.MAPPER.readTree(TELEGRAM.resolve("plugin.json").toFile()).path("setup");
        check(setup.path("command").toString().equals("[\"jbang\",\"TelegramSetup.java\"]"), "command: " + setup);
        check(setup.path("asks").toString().equals("[\"TELEGRAM_BOT_TOKEN\",\"TELEGRAM_ALLOWED_USERS\"]"), "asks: " + setup);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    interface Route { String body(String pathAndQuery); }

    /** A fake Telegram on localhost; TelegramSetup.api points at it while open. */
    static AutoCloseable fake(Map<String, String> routes) throws Exception { return fake(routes, p -> null); }

    static AutoCloseable fake(Map<String, String> routes, Route dynamic) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            String pq = ex.getRequestURI().getRawPath() + (ex.getRequestURI().getRawQuery() != null ? "?" + ex.getRequestURI().getRawQuery() : "");
            String body = routes.containsKey(pq) ? routes.get(pq) : dynamic.body(pq);
            int code = body == null ? 401 : 200;
            byte[] b = (body == null ? "{\"ok\":false}" : body).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        s.start();
        String before = TelegramSetup.api;
        TelegramSetup.api = "http://127.0.0.1:" + s.getAddress().getPort();
        return () -> { TelegramSetup.api = before; s.stop(0); };
    }

    record Run(int code, String out, String last) {}

    static Run run(Path app, String input, Map<String, String> env, String... flags) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("jbang", "TelegramSetup.java"));
        cmd.addAll(List.of(flags));
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd(cmd.toArray(String[]::new))).directory(TELEGRAM.toFile()).redirectErrorStream(true);
        pb.environment().remove("TELEGRAM_BOT_TOKEN");
        pb.environment().remove("TELEGRAM_ALLOWED_USERS");
        pb.environment().putAll(env);
        pb.environment().put("MK8_APP_DIR", app.toString());
        Process p = pb.start();
        try (var w = p.getOutputStream()) { w.write(input.getBytes(StandardCharsets.UTF_8)); }
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));   // a piped JVM writes natively
        int code = p.waitFor();
        String last = out.lines().filter(l -> !l.isBlank() && !l.startsWith("[jbang]") && !l.startsWith("WARNING:"))
                .reduce((a, b) -> b).orElse("").strip();
        return new Run(code, out, last);
    }

    static Map<String, String> mapOf(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }
}
