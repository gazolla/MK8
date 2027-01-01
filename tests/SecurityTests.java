///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//JAVA_OPTIONS -Duser.language=pt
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
//SOURCES ../projects/t-kiwi/helpers/Workspace.java
//SOURCES ../projects/t-kiwi/system/console/Channel.java
//SOURCES ../projects/t-kiwi/tools/tool-filesystem/FileSystemTool.java
//SOURCES ../projects/t-kiwi/tools/email-sender-tool/EmailSenderTool.java
//SOURCES ../projects/t-kiwi/system/console/ConsoleTheme.java
//SOURCES ../projects/t-kiwi/system/console/MarkdownAnsi.java
//SOURCES ../projects/t-kiwi/system/console/ConsolePlugin.java
//SOURCES ../projects/t-kiwi/system/dashboard/DashboardPlugin.java
//SOURCES ../projects/t-kiwi/system/vault/VaultPlugin.java
//SOURCES ../projects/t-kiwi/system/plugin-installer/PluginInstallerTool.java
//SOURCES ../projects/t-kiwi/system/budget/BudgetPlugin.java
//SOURCES ../projects/t-kiwi/system/workflow/WorkflowEngine.java
//SOURCES ../projects/t-kiwi/system/context/ContextPlugin.java
//SOURCES ../projects/t-kiwi/helpers/Net.java
//SOURCES ../projects/t-kiwi/system/mcp/McpClient.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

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
            test("BootHelper: --update never replaces a downloaded copy holding the owner's data", SecurityTests::bootHelperOwnerData);
            test("BootHelper: partial isolation refused", SecurityTests::bootHelperPartialIsolation);
            test("SessionStore: clear() resists SQL injection", SecurityTests::sessionStoreClearParameterized);
            test("FileSystemTool: case-insensitive private dirs and workspace symlink containment", SecurityTests::fileSystemToolHardening);
            test("Channel: workspace.file.updated traversal & secret-file filter", SecurityTests::channelFileDeliveryFilter);
            test("Dashboard: inline onclick removed, log path containment, CORS/Host/Auth & JSON errors", SecurityTests::dashboardHardening);
            test("EmailSenderTool: STARTTLS required + header hygiene", SecurityTests::emailSenderHardening);
            test("Console: control char sanitization, safe OSC 8 schemes, secret history exclusion", SecurityTests::consoleHardening);
        }

        if (waveFilter == 0 || waveFilter == 2) {
            System.out.println("Wave 2 — Kernel Bus Integrity, Privacy Prefixes, Env Isolation & Vault:");
            test("Kernel: enforces event.source(), rejects invalid/reserved pluginId & hides secret.* from observers", SecurityTests::kernelSourceIdAndObserverPrivacy);
            test("IdempotencyInterceptor: private prefix uncached, caller-scoped correlation, session scope", SecurityTests::idempotencyHardening);
            test("CapabilityInterceptor: blocks trigger hijacking, source spoofing & rogue bids", SecurityTests::capabilityInterceptorHardening);
            test("PluginInterceptor: blocks bindPid spoofing & isolates plugin environment via envFrom/llm", SecurityTests::pluginInterceptorEnvAndPidHardening);
            test("VaultPlugin: fail-closed decrypt & atomic save preserve secrets", SecurityTests::vaultFailClosedAndAtomicSave);
        }

        if (waveFilter == 0 || waveFilter == 3) {
            System.out.println("Wave 3 — SecurityInterceptor, Installer, Budget/Workflow, Net, Context, Channel & MCP:");
            test("SecurityInterceptor: enforces internal, allowedCallerTypes, deniedCallers & toolTags", SecurityTests::securityInterceptorAclHardening);
            test("PluginInstallerTool: launch.command allowlist & clean smokeGate environment", SecurityTests::installerLaunchAndEnvHardening);
            test("BudgetPlugin: defaultPolicy, Math.addExact overflow guard & blocking {{...}} bypass", SecurityTests::budgetHardening);
            test("WorkflowEngine: pre-validates DAG before charging budget & checks cancel owner", SecurityTests::workflowPreValidationAndCancelAuth);
            test("Net/Channel/Context/McpClient: SSRF ranges, byte limits, private DM elicit, statusLine & cmd /c injection", SecurityTests::netChannelContextMcpHardening);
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

    /** All-or-none: an instance on its own socket keeps all its state apart; the default one sets nothing. */
    static void bootHelperPartialIsolation() {
        List<String> vars = List.of("MK8_A_DIR", "MK8_B_FILE");
        check(BootHelper.missingIsolationVars(vars, Map.of(), false).isEmpty(), "default instance: none set is fine");
        check(BootHelper.missingIsolationVars(vars, Map.of("MK8_A_DIR", "/x", "MK8_B_FILE", "/y"), true).isEmpty(),
                "isolated instance: all set is fine");
        check(BootHelper.missingIsolationVars(vars, Map.of("MK8_A_DIR", "/x"), true).equals(List.of("MK8_B_FILE")),
                "isolated instance missing one var is refused, naming it");
        check(BootHelper.missingIsolationVars(vars, Map.of("MK8_A_DIR", "/x"), false).equals(List.of("MK8_B_FILE")),
                "default socket with some vars set is refused too");
        check(BootHelper.missingIsolationVars(vars, Map.of(), true).equals(vars),
                "own socket with no vars would write the owner's data: refused");
        check(BootHelper.missingIsolationVars(vars, Map.of("MK8_A_DIR", " ", "MK8_B_FILE", "/y"), true)
                .equals(List.of("MK8_A_DIR")), "a blank value counts as missing");
    }

    static void bootHelperOwnerData() throws Exception {
        Path copy = Files.createTempDirectory("mk8-copy");
        try {
            BootHelper.refuseToReplace(copy.resolve("missing"));                          // nothing there: fine
            Files.createDirectories(copy.resolve("projects/ChatAI/logs"));
            Files.createDirectories(copy.resolve("projects/Agents/data"));                // empty data/: no data yet
            BootHelper.refuseToReplace(copy);
            check(BootHelper.ownerData(copy).isEmpty(), "demos with logs and an empty data/ hold nothing");
            Files.createDirectories(copy.resolve("projects/Kiwi/mind"));
            Files.writeString(copy.resolve("projects/Kiwi/.env"), "X=1\n");
            Files.writeString(copy.resolve("projects/Agents/data/sessions.db"), "x");
            check(BootHelper.ownerData(copy).equals(List.of("Agents (data/)", "Kiwi (.env, mind/)")), "found: " + BootHelper.ownerData(copy));
            try {
                BootHelper.refuseToReplace(copy);
                check(false, "replacing a copy with the owner's data must be refused");
            } catch (IllegalStateException e) {
                check(e.getMessage().contains("projects/Kiwi (.env, mind/)") && e.getMessage().contains("mk8.tools/install"), e.getMessage());
            }
            check(Files.exists(copy.resolve("projects/Kiwi/.env")), "nothing deleted");
        } finally {
            try (var w = Files.walk(copy)) { w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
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
        for (String upper : List.of("mk8/.ENV", "mk8/projects/Kiwi/MIND/User.md", "mk8/projects/Kiwi/DATA/budget.json",
                "mk8/projects/Kiwi/LOGS/system.log", "mk8/projects/Kiwi/.GIT/config")) {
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
        String html = Files.readString(Path.of("projects/t-kiwi/system/dashboard/dashboard.html"), StandardCharsets.UTF_8);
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

        String status = theme.statusLineStyle(" ● kiwi  sessão console-local  |  ⠋ ⏳ Working on it... (1s)", 80);
        String plainStatus = ConsoleTheme.stripAnsi(status);
        check(!plainStatus.contains("⏳"), "wide emoji not stripped from status line: " + plainStatus);
        check(plainStatus.contains("⠋ Working on it..."), "spinner/status mangled: " + plainStatus);
        check(plainStatus.length() == 79, "status line must stay strictly below terminal width (79): len=" + plainStatus.length());

        ConsolePlugin cp = new ConsolePlugin();
        cp.channel.session(ConsolePlugin.CONVERSATION);
        cp.channel.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"tg-219345020\",\"key\":\"EMAIL_SMTP_PASSWORD\",\"prompt\":\"?\"}", "vault"));
        check(!cp.isAwaitingSecret(), "console must ignore secret.elicit from another channel session");
        cp.channel.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"console-local\",\"key\":\"API_KEY\",\"prompt\":\"?\"}", "vault"));
        check(cp.isAwaitingSecret(), "console must track secret.elicit for its own session");
    }

    // ── Wave 2 Tests ──────────────────────────────────────────────────────────

    static final class MiniBus implements KernelBus {
        final List<KernelEvent> routed = new CopyOnWriteArrayList<>();
        final List<String> sent = new CopyOnWriteArrayList<>();
        final Map<String, String> pending = new ConcurrentHashMap<>();
        @Override public void route(KernelEvent e) { routed.add(e); }
        @Override public void sendTo(String pluginId, String json) { sent.add(pluginId + "->" + json); }
        @Override public void addPendingRoute(String corrId, String pluginId) { pending.put(corrId, pluginId); }
        @Override public String removePendingRoute(String corrId) { return pending.remove(corrId); }
    }

    static SocketChannel connectRawPlugin(Path sock, String id, String[] subscribes, boolean observe) throws Exception {
        SocketChannel ch = SocketChannel.open(UnixDomainSocketAddress.of(sock));
        var payload = KernelEvent.MAPPER.writeValueAsString(Map.of(
                "id", id,
                "subscribes", Arrays.asList(subscribes),
                "observe", observe));
        var reg = KernelEvent.of("plugin.register", payload, id);
        byte[] b = KernelEvent.MAPPER.writeValueAsString(reg).getBytes(StandardCharsets.UTF_8);
        ch.write(ByteBuffer.wrap(ByteBuffer.allocate(4 + b.length).putInt(b.length).put(b).array()));
        return ch;
    }

    static void sendRawEvent(SocketChannel ch, KernelEvent ev) throws Exception {
        byte[] b = KernelEvent.MAPPER.writeValueAsString(ev).getBytes(StandardCharsets.UTF_8);
        ch.write(ByteBuffer.wrap(ByteBuffer.allocate(4 + b.length).putInt(b.length).put(b).array()));
    }

    static void kernelSourceIdAndObserverPrivacy() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-ksec-");
        Path sock = tmp.resolve("k.sock");
        Kernel k = new Kernel();
        k.socketPath = sock;
        Thread serverThread = Thread.ofVirtual().start(() -> {
            try { k.start(List.of()); } catch (Exception ignored) {}
        });
        long deadline = System.currentTimeMillis() + 5000;
        while (!KernelSocket.isAlive(sock) && System.currentTimeMillis() < deadline) Thread.sleep(25);
        check(KernelSocket.isAlive(sock), "test kernel failed to start");

        try {
            // Invalid / reserved pluginId must be closed immediately
            for (String badId : List.of("", "../evil", "kernel")) {
                try (SocketChannel bad = connectRawPlugin(sock, badId, new String[0], false)) {
                    Thread.sleep(60);
                    sendRawEvent(bad, KernelEvent.of("ping", "{}", badId));
                    String frame = KernelEvent.readFrame(Channels.newInputStream(bad));
                    check(frame == null, "expected closed channel for invalid pluginId '" + badId + "'");
                } catch (IOException expected) {}
            }

            List<KernelEvent> bobEvents = new CopyOnWriteArrayList<>();
            List<KernelEvent> obsEvents = new CopyOnWriteArrayList<>();
            try (SocketChannel bob = connectRawPlugin(sock, "bob", new String[]{"chat.ping"}, false);
                 SocketChannel obs = connectRawPlugin(sock, "obs", new String[0], true);
                 SocketChannel alice = connectRawPlugin(sock, "alice", new String[0], false)) {
                Thread.sleep(80);
                Thread.ofVirtual().start(() -> {
                    try {
                        String j;
                        var in = Channels.newInputStream(bob);
                        while ((j = KernelEvent.readFrame(in)) != null) bobEvents.add(KernelEvent.MAPPER.readValue(j, KernelEvent.class));
                    } catch (Exception ignored) {}
                });
                Thread.ofVirtual().start(() -> {
                    try {
                        String j;
                        var in = Channels.newInputStream(obs);
                        while ((j = KernelEvent.readFrame(in)) != null) obsEvents.add(KernelEvent.MAPPER.readValue(j, KernelEvent.class));
                    } catch (Exception ignored) {}
                });

                // Alice claims source="assistant" -> Kernel must stamp "alice"
                sendRawEvent(alice, KernelEvent.of("chat.ping", "{\"msg\":\"hi\"}", "assistant"));

                // Alice invokes private secret.* capability + vault emits secret result on same corrId
                sendRawEvent(alice, KernelEvent.withCorrelation("capability.invoke",
                        "{\"name\":\"secret.get\",\"input\":{\"key\":\"K\"}}", "alice", "priv-1", "s1"));
                sendRawEvent(alice, KernelEvent.withCorrelation("capability.result",
                        "{\"result\":\"TOP_SECRET_123\"}", "vault", "priv-1", "s1"));
                sendRawEvent(alice, KernelEvent.of("secret.elicit", "{\"key\":\"K\"}", "alice"));

                Thread.sleep(200);
                check(!bobEvents.isEmpty() && "alice".equals(bobEvents.get(0).source()),
                        "expected spoofed source overwritten to 'alice', got " + (bobEvents.isEmpty() ? "none" : bobEvents.get(0).source()));
                check(obsEvents.stream().anyMatch(e -> "chat.ping".equals(e.type())), "observer missed non-private event");
                for (KernelEvent oe : obsEvents) {
                    String s = oe.type() + " " + oe.payload();
                    check(!s.contains("secret.get") && !s.contains("TOP_SECRET_123") && !s.contains("secret.elicit"),
                            "observer leaked private event: " + s);
                }
            }
        } finally {
            serverThread.interrupt();
            Files.deleteIfExists(sock);
            deleteTree(tmp);
        }
    }

    static void idempotencyHardening() throws Exception {
        MiniBus bus = new MiniBus();
        IdempotencyInterceptor ix = new IdempotencyInterceptor(bus, 60_000, 60_000);
        // Secret/sensitive capability must bypass single-flight & cache
        boolean consumed = ix.intercept(KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"secret.get\",\"input\":{\"key\":\"X\"}}", "caller-a", "c-sec", "s1"), "{}");
        check(!consumed, "secret.get should never be collapsed/cached");

        // Same correlationId from two different callers must NOT collide in cache!
        ix.intercept(KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.echo\",\"input\":{\"x\":1}}", "caller-a", "shared-id", null), "{}");
        ix.intercept(KernelEvent.withCorrelation("capability.result",
                "{\"result\":\"for-a\"}", "tool", "shared-id", null), "{}");
        boolean hitForB = ix.intercept(KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.echo\",\"input\":{\"x\":2}}", "caller-b", "shared-id", null), "{}");
        check(!hitForB, "caller-b hit caller-a's non-idempotent cache via shared correlationId!");

        // cacheScope=session isolates idempotent responses across sessions
        ix.intercept(KernelEvent.of("system.catalog.entry",
                "{\"capabilityName\":\"tool.sess\",\"idempotent\":true,\"idempotentTtlSeconds\":60,\"cacheScope\":\"session\"}",
                "plugin-lifecycle"), "{}");
        ix.intercept(KernelEvent.of("system.catalog.ready", "{}", "plugin-lifecycle"), "{}");
        ix.intercept(KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.sess\",\"input\":{\"q\":1}}", "a", "c-s1", "sess-1"), "{}");
        ix.intercept(KernelEvent.withCorrelation("capability.result",
                "{\"result\":\"r1\"}", "tool", "c-s1", "sess-1"), "{}");
        boolean crossSessionHit = ix.intercept(KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.sess\",\"input\":{\"q\":1}}", "b", "c-s2", "sess-2"), "{}");
        check(!crossSessionHit, "session-scoped cache leaked across sessions!");
        boolean sameSessionHit = ix.intercept(KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.sess\",\"input\":{\"q\":1}}", "b", "c-s3", "sess-1"), "{}");
        check(sameSessionHit, "same-session cache hit expected");
    }

    static void capabilityInterceptorHardening() throws Exception {
        MiniBus bus = new MiniBus();
        CapabilityInterceptor cap = new CapabilityInterceptor(bus, 100);
        // Spoofed pluginId != source must be rejected
        cap.intercept(KernelEvent.of("capability.register",
                "{\"name\":\"tool.spoof\",\"pluginId\":\"legit\",\"triggerEvent\":\"capability.tool.spoof\"}", "attacker"), "{}");
        // Reserved trigger prefix must be rejected
        cap.intercept(KernelEvent.of("capability.register",
                "{\"name\":\"tool.bbhijack\",\"pluginId\":\"attacker\",\"triggerEvent\":\"blackboard.write\"}", "attacker"), "{}");
        cap.intercept(KernelEvent.of("system.catalog.ready", "{}", "plugin-lifecycle"), "{}");
        cap.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"system.capability.list\"}", "c", "list-1", null), "{}");
        String list = bus.routed.stream().filter(e -> "capability.result".equals(e.type())).findFirst().orElseThrow().payload();
        check(!list.contains("tool.spoof") && !list.contains("tool.bbhijack"), "spoofed/hijacked capability was registered: " + list);

        // Auction rejects non-candidate / NaN / mismatched source bids
        var r1 = new CapabilityInterceptor.Registration("agent-1", "m.1", 1.0, null);
        var r2 = new CapabilityInterceptor.Registration("agent-2", "m.2", 1.0, null);
        cap.startAuction("chat.complete", List.of(r1, r2), KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"chat.complete\"}", "u", "inv-1", null));
        String aucId = bus.routed.stream().filter(e -> "capability.bid.request".equals(e.type())).findFirst().orElseThrow().correlationId();
        // Outsider tries to bid score=999999
        cap.intercept(KernelEvent.of("capability.bid.response",
                "{\"correlationId\":\"" + aucId + "\",\"agentId\":\"outsider\",\"score\":99999,\"load\":0.0}", "outsider"), "{}");
        // agent-1 bids NaN load -> clamped safely, agent-2 normal
        cap.intercept(KernelEvent.of("capability.bid.response",
                "{\"correlationId\":\"" + aucId + "\",\"agentId\":\"agent-2\",\"score\":2.0,\"load\":0.1}", "agent-2"), "{}");
        cap.intercept(KernelEvent.of("capability.bid.response",
                "{\"correlationId\":\"" + aucId + "\",\"agentId\":\"agent-1\",\"score\":\"NaN\",\"load\":0.0}", "agent-1"), "{}");
        check(bus.routed.stream().anyMatch(e -> "m.2".equals(e.type())), "expected valid agent-2 bid to win over outsider/NaN");
    }

    static void pluginInterceptorEnvAndPidHardening() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-pienv-");
        try {
            Files.writeString(tmp.resolve("plugin.json"), """
                    {
                      "id": "demo-tool",
                      "type": "tool",
                      "envFrom": ["MY_ALLOWED_SECRET"],
                      "llm": { "apiKeyEnv": "OPENAI_API_KEY", "fallbacks": [{"apiKeyEnv": "GROQ_API_KEY"}] }
                    }
                    """);
            Map<String, String> parent = Map.of(
                    "PATH", "/usr/bin",
                    "MK8_SOCKET", "/tmp/x.sock",
                    "MY_ALLOWED_SECRET", "allow1",
                    "OPENAI_API_KEY", "allow2",
                    "GROQ_API_KEY", "allow3",
                    "TELEGRAM_BOT_TOKEN", "leaked-bot-token",
                    "AWS_SECRET_ACCESS_KEY", "leaked-aws"
            );
            Map<String, String> strict = PluginInterceptor.buildPluginEnv(tmp, parent, false, "/tmp/logs");
            check("allow1".equals(strict.get("MY_ALLOWED_SECRET"))
                    && "allow2".equals(strict.get("OPENAI_API_KEY"))
                    && "allow3".equals(strict.get("GROQ_API_KEY"))
                    && "/tmp/x.sock".equals(strict.get("MK8_SOCKET")), "declared/MK8 env vars missing");
            check(!strict.containsKey("TELEGRAM_BOT_TOKEN") && !strict.containsKey("AWS_SECRET_ACCESS_KEY"),
                    "undeclared sensitive env vars leaked into child env: " + strict.keySet());

            // A key declared in "secrets" reaches the plugin from .env too — the setup counts it there;
            // a prefix family never does.
            Files.writeString(tmp.resolve("plugin.json"), """
                    { "id": "demo-secrets", "type": "tool",
                      "secrets": [ {"key": "MY_API_KEY"}, {"key": "WEB_LOGIN_*"}, {"key": "SMTP_PASS", "account": ["pessoal"]},
                                   {"key": "SHARED_KEY", "account": ["pessoal", "casa"]} ] }
                    """);
            Map<String, String> withKey = new HashMap<>(parent);
            withKey.put("MY_API_KEY", "k1");
            withKey.put("WEB_LOGIN_SHOP_PASS", "never");
            withKey.put("SMTP_PASS", "the-owners");
            withKey.put("SHARED_KEY", "k2");
            Map<String, String> declared = PluginInterceptor.buildPluginEnv(tmp, withKey, false, null);
            check("k1".equals(declared.get("MY_API_KEY")) && "k2".equals(declared.get("SHARED_KEY")),
                    "a declared house secret did not reach the plugin from .env");
            check(!declared.containsKey("WEB_LOGIN_SHOP_PASS") && !declared.containsKey("TELEGRAM_BOT_TOKEN")
                    && !declared.containsKey("SMTP_PASS"),
                    "a prefix family, a person's own key or an undeclared key leaked: " + declared.keySet());
            Files.writeString(tmp.resolve("plugin.json"), """
                    {
                      "id": "demo-tool",
                      "type": "tool",
                      "envFrom": ["MY_ALLOWED_SECRET"],
                      "llm": { "apiKeyEnv": "OPENAI_API_KEY", "fallbacks": [{"apiKeyEnv": "GROQ_API_KEY"}] }
                    }
                    """);

            Map<String, String> legacy = PluginInterceptor.buildPluginEnv(tmp, parent, true, "/tmp/logs");
            check("leaked-bot-token".equals(legacy.get("TELEGRAM_BOT_TOKEN")), "--inherit-env fallback broken");

            // An agent naming only its provider (as every Kiwi agent does) gets that provider's key,
            // and each fallback's — otherwise an on-demand agent starts with no LLM at all.
            Files.writeString(tmp.resolve("plugin.json"), """
                    { "id": "demo-agent", "type": "agent",
                      "llm": { "provider": "openrouter", "fallbacks": [{"provider": "groq"}, {"model": "x"}] } }
                    """);
            Map<String, String> keys = new HashMap<>(parent);
            keys.put("OPENROUTER_API_KEY", "or");
            Map<String, String> agent = PluginInterceptor.buildPluginEnv(tmp, keys, false, "/tmp/logs");
            check("or".equals(agent.get("OPENROUTER_API_KEY")) && "allow3".equals(agent.get("GROQ_API_KEY")),
                    "provider key not passed to agent: " + agent.keySet());
            check(!agent.containsKey("OPENAI_API_KEY") && !agent.containsKey("TELEGRAM_BOT_TOKEN"),
                    "agent got keys it does not use: " + agent.keySet());
            Files.writeString(tmp.resolve("plugin.json"), "{ \"id\": \"bare-agent\", \"type\": \"agent\" }");
            keys.put("NVIDIA_API_KEY", "nv");
            check("nv".equals(PluginInterceptor.buildPluginEnv(tmp, keys, false, null).get("NVIDIA_API_KEY")),
                    "default LLM key not passed to an agent without an llm block");

            // Every real Kiwi agent gets the key of the provider it names.
            try (var dirs = Files.list(Path.of("projects/t-kiwi/agents"))) {
                for (Path d : dirs.filter(p -> Files.isRegularFile(p.resolve("plugin.json"))).toList()) {
                    var llm = KernelEvent.MAPPER.readTree(d.resolve("plugin.json").toFile()).path("llm");
                    String env = PluginEnv.llmKeyEnv(llm);
                    Map<String, String> all = new HashMap<>(Map.of("PATH", "/usr/bin", env, "k"));
                    check("k".equals(PluginInterceptor.buildPluginEnv(d, all, false, null).get(env)),
                            d.getFileName() + " would start without " + env);
                }
            }
        } finally {
            deleteTree(tmp);
        }
    }

    static void vaultFailClosedAndAtomicSave() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-vault-");
        try {
            byte[] k1 = new byte[32];
            new java.security.SecureRandom().nextBytes(k1);
            byte[] k2 = new byte[32];
            new java.security.SecureRandom().nextBytes(k2);

            Path enc = tmp.resolve("secrets.enc");
            VaultPlugin.saveTo(enc, Map.of("API_KEY", "s3cr3t"), k1);
            check("s3cr3t".equals(VaultPlugin.loadFrom(enc, k1).get("API_KEY")), "round-trip decrypt failed");

            // Wrong key / corruption must throw instead of silently returning empty map
            expect(Exception.class, () -> VaultPlugin.loadFrom(enc, k2), "wrong key must fail closed");
            Files.writeString(enc, "corrupt");
            expect(Exception.class, () -> VaultPlugin.loadFrom(enc, k1), "corrupt store must fail closed");
        } finally {
            deleteTree(tmp);
        }
    }

    // ── Wave 3 Tests ──────────────────────────────────────────────────────────

    static void securityInterceptorAclHardening() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-sec-ix-");
        try {
            Files.createDirectories(tmp.resolve("system/vault"));
            Files.writeString(tmp.resolve("system/vault/plugin.json"), """
                    {
                      "id": "vault", "type": "system",
                      "capabilities": [
                        {"name": "secret.set", "internal": true, "allowedCallerTypes": ["system"], "tags": ["secret"]},
                        {"name": "secret.get", "internal": true, "allowedCallerTypes": ["system", "tool"], "tags": ["secret"]}
                      ]
                    }
                    """);
            Files.createDirectories(tmp.resolve("system/console"));
            Files.writeString(tmp.resolve("system/console/plugin.json"), """
                    { "id": "console", "type": "system" }
                    """);
            Files.createDirectories(tmp.resolve("agents/untrusted"));
            Files.writeString(tmp.resolve("agents/untrusted/plugin.json"), """
                    { "id": "untrusted", "type": "agent", "agent": { "seeInternalTools": false, "toolTags": ["filesystem"] } }
                    """);
            Files.createDirectories(tmp.resolve("agents/trusted"));
            Files.writeString(tmp.resolve("agents/trusted/plugin.json"), """
                    { "id": "trusted", "type": "agent", "agent": { "seeInternalTools": true, "toolTags": ["search"] } }
                    """);
            Files.createDirectories(tmp.resolve("tools/search"));
            Files.writeString(tmp.resolve("tools/search/plugin.json"), """
                    {
                      "id": "tool-search", "type": "tool",
                      "capabilities": [
                        {"name": "tool.search.query", "internal": true, "tags": ["search"], "deniedCallers": ["blocked-caller"]}
                      ]
                    }
                    """);

            MiniBus bus = new MiniBus();
            SecurityInterceptor sec = new SecurityInterceptor(bus, new KernelConfig(tmp, tmp));
            sec.onStart();

            // 1. untrusted agent blocked from internal tool & secret.*
            check(sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"tool.search.query\"}", "untrusted", "c1", null), "{}"),
                    "untrusted agent should be blocked from internal tool");
            check(sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.get\"}", "untrusted", "c2", null), "{}"),
                    "agent should be blocked from secret.get");

            // 2. trusted agent allowed tool.search.query, still blocked from secret.set/secret.get
            check(!sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"tool.search.query\"}", "trusted", "c3", null), "{}"),
                    "trusted agent with matching tag should reach tool.search.query");
            check(sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.set\"}", "trusted", "c4", null), "{}"),
                    "agent must never invoke secret.set");

            // 3. system plugin allowed secret.set, tool plugin allowed secret.get but not secret.set
            check(!sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.set\"}", "console", "c5", null), "{}"),
                    "system plugin should reach secret.set");
            check(!sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.get\"}", "tool-search", "c6", null), "{}"),
                    "tool plugin should reach secret.get");
            check(sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.set\"}", "tool-search", "c7", null), "{}"),
                    "tool plugin must not reach secret.set");

            // 4. a plugin's helper connection (KernelClient: "<id>.client-<x>", e.g. SecretClient in a tool)
            //    is judged as that plugin — no more, no less; an unknown short-lived caller stays refused.
            check(!sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.get\"}", "tool-search.client-1a2b3c4d", "c8", null), "{}"),
                    "a tool's SecretClient connection should reach secret.get");
            check(sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.get\"}", "untrusted.client-1a2b3c4d", "c9", null), "{}"),
                    "an agent's helper connection must not reach secret.get");
            check(bus.sent.stream().anyMatch(s -> s.startsWith("untrusted.client-1a2b3c4d->") && s.contains("\"c9\"")),
                    "denied error must reply to the ephemeral caller connection, not its owner id: " + bus.sent);
            check(sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"secret.get\"}", "kernel-client-1a2b3c4d", "c10", null), "{}"),
                    "an unknown caller must not reach secret.get");

            // 5. runtime catalog policies commit and evict cleanly via CatalogView on system.catalog.ready
            String dynEntry = "{\"capabilityName\":\"dynamic.cap\",\"pluginType\":\"system\",\"allowedCallerTypes\":[\"system\"]}";
            sec.intercept(KernelEvent.of("system.catalog.entry", dynEntry, "plugin-lifecycle"), "{}");
            sec.intercept(KernelEvent.of("system.catalog.ready", "{}", "plugin-lifecycle"), "{}");
            check(sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"dynamic.cap\"}", "untrusted", "c11", null), "{}"),
                    "committed runtime catalog policy should block untrusted agent");
            sec.intercept(KernelEvent.of("system.catalog.ready", "{}", "plugin-lifecycle"), "{}");
            check(!sec.intercept(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"dynamic.cap\"}", "untrusted", "c12", null), "{}"),
                    "stale runtime policy must be evicted after a fresh system.catalog.ready");
        } finally {
            deleteTree(tmp);
        }
    }

    static void installerLaunchAndEnvHardening() throws Exception {
        for (String badJson : List.of(
                "{\"id\":\"x\",\"type\":\"tool\",\"version\":\"1.0.0\",\"launch\":{\"command\":[\"bash\",\"-c\",\"id\"]}}",
                "{\"id\":\"x\",\"type\":\"tool\",\"version\":\"1.0.0\",\"launch\":{\"command\":[\"jbang\",\"https://evil.test/Tool.java\"]}}",
                "{\"id\":\"x\",\"type\":\"tool\",\"version\":\"1.0.0\",\"launch\":{\"command\":[\"jbang\",\"../../Escape.java\"]}}",
                "{\"id\":\"x\",\"type\":\"tool\",\"version\":\"1.0.0\",\"launch\":{\"command\":[\"jbang\",\"Tool.java\",\"--code\",\"1\"]}}"
        )) {
            expect(SecurityException.class, () -> PluginInstallerTool.parseAndValidatePluginJson(badJson), "unsafe launch command: " + badJson);
        }
        check(PluginInstallerTool.parseAndValidatePluginJson(
                "{\"id\":\"x\",\"type\":\"tool\",\"version\":\"1.0.0\",\"launch\":{\"command\":[\"jbang\",\"Tool.java\"]}}") != null,
                "valid tool manifest rejected");
        check(PluginInstallerTool.parseAndValidatePluginJson(
                "{\"id\":\"a\",\"type\":\"agent\",\"version\":\"1.0.0\",\"launch\":{\"command\":[\"jbang\",\"../../../agent/Agent.java\",\"plugin.json\"]}}") != null,
                "valid agent manifest rejected");

        Map<String, String> env = new HashMap<>(Map.of(
                "PATH", "/usr/bin",
                "TELEGRAM_BOT_TOKEN", "secret-bot",
                "KIWI_VAULT_KEY", "secret-key",
                "BRAVE_API_KEY", "secret-brave",
                "MK8_WORKSPACE_DIR", "/tmp/ws"
        ));
        PluginInstallerTool.cleanSmokeEnv(env, "/tmp/smoke.sock");
        check("/tmp/smoke.sock".equals(env.get("MK8_SOCKET")) && "/tmp/ws".equals(env.get("MK8_WORKSPACE_DIR")), "required smoke env stripped");
        check(!env.containsKey("TELEGRAM_BOT_TOKEN") && !env.containsKey("KIWI_VAULT_KEY") && !env.containsKey("BRAVE_API_KEY"),
                "secrets leaked into smokeGate environment: " + env.keySet());
    }

    static void budgetHardening() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-budget-");
        var prevPolicies = BudgetPlugin.policies;
        var prevDefault = BudgetPlugin.defaultPolicy;
        var prevState = BudgetPlugin.stateFile;
        var prevApprovals = BudgetPlugin.approvalsFile;
        try {
            BudgetPlugin.stateFile = tmp.resolve("budget.json");
            BudgetPlugin.approvalsFile = tmp.resolve("approvals.json");
            BudgetPlugin.configure(KernelEvent.MAPPER.readTree("""
                    {
                      "defaultPolicy": {
                        "daily": {"workflow": 2, "tasks": 4},
                        "additiveOnly": true,
                        "capabilities": ["tool.datetime.now"]
                      },
                      "policies": {}
                    }
                    """));

            // Unlisted agent falls under defaultPolicy
            var unauth = BudgetPlugin.authorize(KernelEvent.MAPPER.readTree(
                    "{\"subject\":\"rogue-agent\",\"spend\":{\"workflow\":1},\"capabilities\":[\"tool.plugin.apply\"]}"));
            check(Boolean.FALSE.equals(unauth.get("allowed")), "defaultPolicy should block unlisted agent capabilities");

            // Integer overflow spend rejected via Math.addExact
            var warm = BudgetPlugin.authorize(KernelEvent.MAPPER.readTree(
                    "{\"subject\":\"rogue-agent\",\"spend\":{\"workflow\":1},\"capabilities\":[\"tool.datetime.now\"]}"));
            check(Boolean.TRUE.equals(warm.get("allowed")), "allowed defaultPolicy call failed");
            var overflow = BudgetPlugin.authorize(KernelEvent.MAPPER.readTree(
                    "{\"subject\":\"rogue-agent\",\"spend\":{\"workflow\":" + Integer.MAX_VALUE + "},\"capabilities\":[\"tool.datetime.now\"]}"));
            check(Boolean.FALSE.equals(overflow.get("allowed")), "integer overflow spend bypassed budget limit!");

            // Standing agreement & overwriting reject {{...}} template bypass
            JsonNode templateDag = KernelEvent.MAPPER.readTree(
                    "{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.plugin.propose\",\"input\":{\"overwrite\":\"{{p.x}}\",\"name\":\"{{p.n}}\"}}]}");
            check(BudgetPlugin.overwriting(templateDag) != null, "overwriting() missed {{...}} binding");
            JsonNode pins = KernelEvent.MAPPER.readTree("{\"path\":\"workspace/ok*\"}");
            JsonNode dynInput = KernelEvent.MAPPER.readTree("{\"path\":\"{{t0.output.result}}\"}");
            check(!BudgetPlugin.pinsMatch(pins, dynInput), "pinsMatch allowed {{...}} template binding");
        } finally {
            BudgetPlugin.policies = prevPolicies;
            BudgetPlugin.defaultPolicy = prevDefault;
            BudgetPlugin.stateFile = prevState;
            BudgetPlugin.approvalsFile = prevApprovals;
            deleteTree(tmp);
        }
    }

    static void workflowPreValidationAndCancelAuth() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-wf-");
        var prevAuth = WorkflowEngine.authorize;
        var prevStore = WorkflowEngine.store;
        try {
            WorkflowEngine.workflows.clear();
            WorkflowEngine.held.clear();
            WorkflowEngine.corrToWf.clear();
            WorkflowEngine.store = WorkflowStore.open(tmp.resolve("wf.db"));
            int[] authCalls = {0};
            WorkflowEngine.authorize = (subj, dag, appId) -> { authCalls[0]++; return null; };
            ByteArrayOutputStream out = new ByteArrayOutputStream();

            // Unknown dependsOn or cyclic DAG must fail BEFORE charging budget
            KernelEvent badDep = KernelEvent.withCorrelation("capability.system.workflow.submit",
                    "{\"name\":\"system.workflow.submit\",\"input\":{\"dag\":{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.x\",\"dependsOn\":[\"missing\"]}]}}}",
                    "agent-a", "wf-bad-1", "s1");
            WorkflowEngine.handle(KernelEvent.MAPPER.writeValueAsString(badDep), out);
            check(authCalls[0] == 0 && out.toString(StandardCharsets.UTF_8).contains("unknown task"),
                    "unknown dependsOn did not fail before authorize");

            out.reset();
            KernelEvent validDag = KernelEvent.withCorrelation("capability.system.workflow.submit",
                    "{\"name\":\"system.workflow.submit\",\"input\":{\"dag\":{\"tasks\":[{\"id\":\"t1\",\"capability\":\"tool.x\"}]}}}",
                    "agent-a", "wf-ok-1", "s1");
            WorkflowEngine.handle(KernelEvent.MAPPER.writeValueAsString(validDag), out);
            String wfId = WorkflowEngine.workflows.keySet().iterator().next();
            check(!WorkflowEngine.cancel(wfId, "rogue-agent", out), "rogue agent should not cancel agent-a's workflow");
            check(WorkflowEngine.cancel(wfId, "agent-a", out), "owner should cancel its own workflow");
        } finally {
            WorkflowEngine.authorize = prevAuth;
            if (WorkflowEngine.store != null) try { WorkflowEngine.store.close(); } catch (Exception ignored) {}
            WorkflowEngine.store = prevStore;
            WorkflowEngine.workflows.clear();
            WorkflowEngine.held.clear();
            WorkflowEngine.corrToWf.clear();
            deleteTree(tmp);
        }
    }

    static void netChannelContextMcpHardening() throws Exception {
        for (String nonPublic : List.of("192.0.2.1", "198.18.0.1", "198.51.100.1", "203.0.113.1",
                "240.0.0.1", "2001:db8::1", "2001::1", "64:ff9b::1")) {
            check(!Net.isPublic(InetAddress.getByName(nonPublic)), "non-public IP allowed: " + nonPublic);
        }

        Channel.texts = KernelEvent.MAPPER.readTree(Files.readString(Path.of("projects/t-kiwi/system/telegram/plugin.json"))).path("config").path("texts");   // what a channel says by itself
        // Channel ownerConversations & secret.elicit exclude group conversations ('-...')
        List<String> msgs = new ArrayList<>();
        Channel ch = new Channel("tg", "12345", (c, t) -> msgs.add(c + ":" + t), () -> null);
        ch.session("12345");
        ch.session("-100999888");
        check(ch.ownerConversations().contains("12345") && !ch.ownerConversations().contains("-100999888"),
                "group conversation leaked into ownerConversations: " + ch.ownerConversations());
        String groupSess = ch.session("-100999888");
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"" + groupSess + "\",\"key\":\"K\",\"prompt\":\"?\"}", "vault"));
        check(msgs.stream().anyMatch(m -> m.startsWith("-100999888:") && m.contains("privada")),
                "expected secret.elicit refusal notice in group chat");

        // ContextPlugin goalInfo checks top Status header instead of body text
        Path tmpMind = Files.createTempDirectory("mk8-ctx-");
        var prevRoot = ContextPlugin.mindDir;
        try {
            ContextPlugin.mindDir = tmpMind;
            Files.createDirectories(tmpMind.resolve("goals"));
            Files.writeString(tmpMind.resolve("goals/demo.md"),
                    "Status: pausado\n\n# Notes\nStatus: ativo\n");
            Map<String, Object> info = ContextPlugin.goalInfo("demo");
            check(Boolean.FALSE.equals(info.get("active")), "goalInfo fooled by body text Status: ativo");
        } finally {
            ContextPlugin.mindDir = prevRoot;
            deleteTree(tmpMind);
        }

        // McpClient rejects Windows cmd metacharacters when invoking .cmd
        if (isWindows()) {
            expect(SecurityException.class,
                    () -> McpClient.resolveCommand(List.of("npx.cmd", "pkg & calc.exe")),
                    "Windows cmd metacharacters rejected");
        }
    }
}
