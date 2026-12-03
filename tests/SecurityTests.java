///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//DEPS org.xerial:sqlite-jdbc:3.46.1.3
//DEPS com.sun.mail:jakarta.mail:2.0.1
//DEPS dev.langchain4j:langchain4j:1.0.0-beta3
//DEPS io.modelcontextprotocol.sdk:mcp:0.10.0
//DEPS org.aesh:aesh:3.19.3
//SOURCES ../kernel/Kernel.java
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../kernel/SafePath.java
//SOURCES ../helpers/BootHelper.java
//SOURCES ../agent/SessionStore.java
//SOURCES ../projects/Kiwi/helpers/Workspace.java
//SOURCES ../projects/Kiwi/helpers/Channel.java
//SOURCES ../projects/Kiwi/tools/filesystem/FileSystemTool.java
//SOURCES ../projects/Kiwi/tools/email-sender-tool/EmailSenderTool.java
//SOURCES ../projects/Kiwi/system/console/ConsoleTheme.java
//SOURCES ../projects/Kiwi/system/console/MarkdownAnsi.java
//SOURCES ../projects/Kiwi/system/console/ConsolePlugin.java
//SOURCES ../projects/Kiwi/system/dashboard/DashboardPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/**
 * Automated security regression suite organized into evolutionary waves matching
 * the security hardening plan.
 *
 * Usage:
 *   jbang tests/SecurityTests.java            # runs all implemented waves
 *   jbang tests/SecurityTests.java --wave=1   # runs only Wave 1
 */
public class SecurityTests {

    static int passed = 0, failed = 0;

    interface TestBody { void run() throws Exception; }

    static void test(String name, TestBody body) {
        try {
            body.run();
            System.out.println("  OK   " + name);
            passed++;
        } catch (Throwable t) {
            System.out.println("  FAIL " + name + " -> " + t.getClass().getSimpleName() + ": " + t.getMessage());
            failed++;
        }
    }

    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    static void expect(Class<? extends Throwable> type, TestBody body, String label) throws Exception {
        try {
            body.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) return;
            throw new AssertionError(label + ": expected " + type.getSimpleName() + " but got " + t);
        }
        throw new AssertionError(label + ": expected " + type.getSimpleName() + " but nothing was thrown");
    }

    static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (var s = Files.walk(root)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) && isWindows()
                            && Files.isSymbolicLink(p)) {
                        Files.deleteIfExists(p);
                    } else {
                        Files.deleteIfExists(p);
                    }
                } catch (Exception ignored) {
                    try { p.toFile().delete(); } catch (Exception ignored2) {}
                }
            });
        }
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** Creates a directory link (symbolic link or Windows junction) to test containment. Returns false if unsupported. */
    static boolean createDirLink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (Exception e) {
            if (!isWindows()) return false;
            try {
                Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                        link.toAbsolutePath().toString(), target.toAbsolutePath().toString())
                        .redirectErrorStream(true).start();
                p.waitFor();
                return Files.exists(link);
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int waveFilter = 0;
        for (String a : args) {
            if (a.startsWith("--wave=")) waveFilter = Integer.parseInt(a.substring("--wave=".length()));
        }

        if (waveFilter == 0 || waveFilter == 1) {
            System.out.println("Wave 1 — Input, Path Traversal, SQLi, XSS/CORS & Console/Email:");
            test("SafePath: identifier validation", SecurityTests::safePathIds);
            test("SafePath: traversal and symlink/junction containment", SecurityTests::safePathContainment);
            test("BootHelper: Zip Slip prevention", SecurityTests::bootHelperZipSlip);
            test("BootHelper: .env key validation", SecurityTests::bootHelperDotEnv);
            test("SessionStore: clear() resists SQL injection", SecurityTests::sessionStoreClearParameterized);
            test("FileSystemTool: case-insensitive private dirs and workspace symlink containment", SecurityTests::fileSystemToolHardening);
            test("Channel: workspace.file.updated traversal & secret-file filter", SecurityTests::channelFileDeliveryFilter);
            test("Dashboard: inline onclick removed, log path containment, CORS/Host/Auth & JSON errors", SecurityTests::dashboardHardening);
            test("EmailSenderTool: STARTTLS required + header hygiene", SecurityTests::emailSenderHardening);
            test("Console: control char sanitization, safe OSC 8 schemes, secret history exclusion", SecurityTests::consoleHardening);
        }

        System.out.println("\nSummary: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    // ── Wave 1 Tests ──────────────────────────────────────────────────────────

    static void safePathIds() {
        check("plugin.a-1_b".equals(SafePath.requireSafeId("plugin.a-1_b")), "valid id rejected");
        for (String bad : List.of("", " ", ".", "..", "a..b", ".env", "../x", "a/b", "a\\b", "a\0b")) {
            expectNoThrowWrapper(IllegalArgumentException.class, () -> SafePath.requireSafeId(bad), "bad id " + bad);
        }
    }

    static void expectNoThrowWrapper(Class<? extends Throwable> type, TestBody body, String label) {
        try {
            expect(type, body, label);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    static void safePathContainment() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-safepath-");
        Path inside = tmp.resolve("root");
        Path outside = tmp.resolve("outside");
        Files.createDirectories(inside);
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("secret.txt"), "top-secret");

        try {
            Path ok = SafePath.resolveWithin(inside, "sub/new.txt");
            check(ok.startsWith(inside.toRealPath()), "valid child path escaped root");
            expect(SecurityException.class, () -> SafePath.resolveWithin(inside, "../outside/secret.txt"), "dotdot escape");
            expect(SecurityException.class, () -> SafePath.resolveWithin(inside, outside.resolve("secret.txt").toString()), "absolute escape");
            expect(SecurityException.class, () -> SafePath.resolveWithin(inside, "bad\0name"), "null byte");

            Path link = inside.resolve("escape-link");
            if (createDirLink(link, outside)) {
                expect(SecurityException.class, () -> SafePath.resolveWithin(inside, "escape-link/secret.txt"), "existing symlink/junction read");
                expect(SecurityException.class, () -> SafePath.resolveWithin(inside, "escape-link/new.txt"), "non-existent target under symlink/junction");
            }
        } finally {
            deleteTree(tmp);
        }
    }

    static void bootHelperZipSlip() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-zipslip-");
        try {
            expect(SecurityException.class, () -> BootHelper.safeCacheTarget(tmp, "../../evil.txt"), "zip slip blocked");
            expect(SecurityException.class, () -> BootHelper.safeCacheTarget(tmp, "/abs/evil.txt"), "absolute path blocked");
            Path ok = BootHelper.safeCacheTarget(tmp, "kernel/Kernel.java");
            check(ok.startsWith(tmp.toRealPath()), "valid extract path allowed");
        } finally {
            deleteTree(tmp);
        }
    }

    static void bootHelperDotEnv() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-dotenv-");
        try {
            Path env = tmp.resolve(".env");
            Files.writeString(env, """
                    # comment
                    MK8_SAFE_TEST_KEY="hello"
                    BAD-KEY=nope
                    123BAD=nope
                    """);
            Map<String, String> parsed = BootHelper.parseDotEnv(env);
            check("hello".equals(parsed.get("MK8_SAFE_TEST_KEY")), "valid env key parsed");
            check(!parsed.containsKey("BAD-KEY") && !parsed.containsKey("123BAD"), "invalid env keys rejected");
        } finally {
            deleteTree(tmp);
        }
    }

    static void sessionStoreClearParameterized() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-sess-");
        try {
            // Invalid agentId must be rejected by path/id guard
            expect(IllegalArgumentException.class, () -> new SessionStore("../evil", tmp), "traversal agentId blocked");

            // Parameterized clear() must not affect sibling agent rows even with SQL metacharacters
            Path sharedDb = tmp.resolve("sessions.db");
            String evilId = "evil' OR '1'='1";
            SessionStore victim = new SessionStore("victim", sharedDb, true);
            victim.open();
            victim.save("s1", List.of(dev.langchain4j.data.message.UserMessage.from("hello")));
            SessionStore attacker = new SessionStore(evilId, sharedDb, true);
            attacker.open();
            attacker.save("s2", List.of(dev.langchain4j.data.message.UserMessage.from("attack")));
            attacker.clear();

            try (java.sql.Connection c = DriverManager.getConnection("jdbc:sqlite:" + sharedDb);
                 PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM sessions WHERE agent_id = ?")) {
                ps.setString(1, "victim");
                ResultSet rs = ps.executeQuery();
                check(rs.next() && rs.getInt(1) == 1, "SQL injection wiped victim session! count=" + rs.getInt(1));
            }
            victim.close();
            attacker.close();
        } finally {
            deleteTree(tmp);
        }
    }

    static void fileSystemToolHardening() throws Exception {
        for (String upper : List.of(".ENV", "projects/Kiwi/MIND/User.md", "projects/Kiwi/DATA/budget.json",
                "projects/Kiwi/LOGS/system.log", "projects/Kiwi/.GIT/config")) {
            expect(SecurityException.class, () -> FileSystemTool.resolveReadable(upper), "case-insensitive private " + upper);
        }
        // Workspace junction escape test
        Path ws = Workspace.ROOT;
        Files.createDirectories(ws);
        Path tmpOut = Files.createTempDirectory("mk8-fs-out-");
        Files.writeString(tmpOut.resolve("leak.txt"), "secret");
        Path junction = ws.resolve("_sec_test_junc_" + System.nanoTime());
        try {
            if (createDirLink(junction, tmpOut)) {
                String rel = junction.getFileName().toString() + "/leak.txt";
                expect(SecurityException.class, () -> FileSystemTool.resolve(rel), "workspace junction write/resolve blocked");
                expect(SecurityException.class, () -> FileSystemTool.resolveReadable("workspace/" + rel), "workspace junction read blocked");
            }
        } finally {
            deleteTree(junction);
            deleteTree(tmpOut);
        }
    }

    static void channelFileDeliveryFilter() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-ch-sec-");
        Path inside = Files.createDirectories(tmp.resolve("ws"));
        Path safeFile = Files.writeString(inside.resolve("report.txt"), "ok");
        Path outside = Files.writeString(tmp.resolve("leak.txt"), "secret");
        List<Path> delivered = new ArrayList<>();
        Channel.Surface s = new Channel.Surface() {
            @Override public void text(String c, String t) {}
            @Override public void file(String c, Path f) { delivered.add(f); }
        };
        try {
            Channel ch = new Channel("testch", "owner", s, () -> null).restrictFilesTo(inside);
            ch.session("owner");
            ch.handle(KernelEvent.withSession("workspace.file.updated",
                    "{\"path\":" + KernelEvent.MAPPER.writeValueAsString(outside.toString()) + "}", "evil", "testch-owner"));
            ch.handle(KernelEvent.withSession("workspace.file.updated",
                    "{\"path\":\"../leak.txt\"}", "evil", "testch-owner"));
            ch.handle(KernelEvent.withSession("workspace.file.updated",
                    "{\"path\":\"vault.key\"}", "evil", "testch-owner"));
            ch.handle(KernelEvent.withSession("workspace.file.updated",
                    "{\"path\":" + KernelEvent.MAPPER.writeValueAsString(safeFile.toString()) + "}", "tool", "testch-owner"));
            ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"done\"}", "assistant", "testch-owner"));
            check(delivered.size() == 1 && delivered.get(0).getFileName().toString().equals("report.txt"),
                    "unexpected delivered files: " + delivered);
        } finally {
            deleteTree(tmp);
        }
    }

    static void dashboardHardening() throws Exception {
        String html = Files.readString(Path.of("projects/Kiwi/system/dashboard/dashboard.html"), StandardCharsets.UTF_8);
        check(!html.contains("onclick="), "dashboard.html still has inline onclick handlers");

        Path tmpLogs = Files.createTempDirectory("mk8-dashlogs-");
        Path outside = Files.writeString(tmpLogs.getParent().resolve("secret-" + System.nanoTime() + ".log"), "topsecret");
        Files.writeString(tmpLogs.resolve("system.log"), "ok line\n");
        com.sun.net.httpserver.HttpServer server = null;
        try {
            expect(IllegalArgumentException.class, () -> DashboardPlugin.resolveLogFileSafe(tmpLogs, "../" + outside.getFileName()), "dotdot log");
            expect(IllegalArgumentException.class, () -> DashboardPlugin.resolveLogFileSafe(tmpLogs, ".env"), ".env log");
            Path safeLog = DashboardPlugin.resolveLogFileSafe(tmpLogs, "system");
            check(safeLog.getFileName().toString().equals("system.log"), "valid log lookup failed");

            String errJson = DashboardPlugin.formatErrorJson("bad \"quote\"\nline");
            JsonNode parsed = KernelEvent.MAPPER.readTree(errJson);
            check(parsed.get("error").asText().contains("\"quote\""), "error JSON broke escaping");

            // Boot Dashboard HTTP server with auth required on ephemeral port
            DashboardPlugin dash = new DashboardPlugin(tmpLogs, "127.0.0.1", 0, "", true);
            server = dash.startHttpServer();
            int port = server.getAddress().getPort();
            HttpClient client = HttpClient.newBuilder().build();

            // Unauthenticated API -> 401 and no CORS wildcard
            HttpResponse<String> unauth = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/state")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            check(unauth.statusCode() == 401, "expected 401 without token, got " + unauth.statusCode());
            check(unauth.headers().firstValue("Access-Control-Allow-Origin").isEmpty(), "unexpected wildcard CORS header");

            // Cross-origin request -> 403
            HttpResponse<String> crossOrigin = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/state"))
                            .header("Origin", "https://evil.example")
                            .header("Authorization", "Bearer " + dash.authToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            check(crossOrigin.statusCode() == 403, "expected 403 for untrusted Origin, got " + crossOrigin.statusCode());

            // Valid Bearer token -> 200 and no CORS *
            HttpResponse<String> authed = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/logs/system"))
                            .header("Authorization", "Bearer " + dash.authToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            check(authed.statusCode() == 200 && authed.body().contains("ok line"), "authenticated logs failed: " + authed.statusCode());

            // Traversal via API -> 400
            HttpResponse<String> badLog = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/logs/..%2Fsecret"))
                            .header("Authorization", "Bearer " + dash.authToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            check(badLog.statusCode() == 400 || badLog.statusCode() == 403, "expected 400 on bad log path, got " + badLog.statusCode());

            // Valid ?token= -> 200 + HttpOnly SameSite=Strict cookie
            HttpResponse<String> idx = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/?token=" + dash.authToken))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            check(idx.statusCode() == 200 || idx.statusCode() == 500 /* no htmlBytes loaded in unit ctor */,
                    "expected query token acceptance, got " + idx.statusCode());
            // Check cookie issued on token param
            check(idx.headers().allValues("Set-Cookie").stream().anyMatch(c -> c.contains("HttpOnly") && c.contains("SameSite=Strict")),
                    "expected HttpOnly SameSite=Strict cookie");
        } finally {
            if (server != null) server.stop(0);
            Files.deleteIfExists(outside);
            deleteTree(tmpLogs);
        }
    }

    static void emailSenderHardening() throws Exception {
        Properties props = EmailSenderTool.smtpProperties("smtp.example.com", "587");
        check("true".equals(props.getProperty("mail.smtp.starttls.required")), "starttls.required missing");
        check("true".equals(props.getProperty("mail.smtp.ssl.checkserveridentity")), "ssl.checkserveridentity missing");
        String clean = EmailSenderTool.sanitizeHeader("Subject\r\nBcc: evil@example.com\u001b[0m");
        check(!clean.contains("\r") && !clean.contains("\n") && !clean.contains("\u001b"), "header injection/control chars not stripped");
    }

    static void consoleHardening() throws Exception {
        String sanitized = ConsoleTheme.sanitize("hello\u001b[31mred\u0007\nworld", true);
        check(!sanitized.contains("\u001b") && !sanitized.contains("\u0007"), "control chars not stripped from ConsoleTheme.sanitize");

        ConsoleTheme theme = new ConsoleTheme();
        theme.colorEnabled = true;
        theme.hyperlinks = true;
        String badLink = theme.link("click", "javascript:alert(1)");
        check(!badLink.contains("\u001b]8;;javascript:"), "javascript: OSC 8 link emitted!");
        String okLink = theme.link("docs", "https://example.com");
        check(okLink.contains("\u001b]8;;https://example.com\u0007"), "valid https: OSC 8 link broke");

        check(!ConsolePlugin.shouldPersistHistory("/invoke secret.set EMAIL_SMTP_PASSWORD=abc"), "secret invocation persisted to history");
        check(ConsolePlugin.shouldPersistHistory("/status"), "normal command blocked from history");
    }
}
