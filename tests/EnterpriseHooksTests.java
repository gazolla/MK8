///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/Kernel.java
//SOURCES ../kernel/interceptors/audit/AuditInterceptor.java
//SOURCES ../helpers/Plugins.java
//SOURCES ../helpers/RegistryClient.java
//SOURCES ../launcher/Boot.java

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * EnterpriseHooksTests — verifies the decoupled extension points in MK8 Core:
 *   1. Boot.resolveKernelExtensions (declarative app.json/kernel.json + env + before:/after:)
 *   2. RegistryClient dynamic MK8_REGISTRY_URL and MK8_REGISTRY_TOKEN Bearer auth
 *   3. AuditInterceptor lossless JSONL recording + secret.* and sensitive-key redaction
 *
 * Run: jbang tests/EnterpriseHooksTests.java
 */
public class EnterpriseHooksTests {

    static int passed = 0, failed = 0;

    public static void main(String[] args) {
        test("Boot: defaults without declarative or env",                 EnterpriseHooksTests::bootDefaults);
        test("Boot: declarative app.json + kernel.json + env before/after", EnterpriseHooksTests::bootDeclarativeAndEnv);
        test("RegistryClient: dynamic URL and Bearer token header",       EnterpriseHooksTests::registryUrlAndToken);
        test("AuditInterceptor: lossless JSONL and secret redaction",     EnterpriseHooksTests::auditInterceptorLossless);
        test("Kernel: --strict-interceptors aborts fail-closed without opening socket", EnterpriseHooksTests::strictInterceptorsFailClosed);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void bootDefaults() {
        Boot.KernelExtensions ext = Boot.resolveKernelExtensions(null, null, Map.of());
        check(ext.extraSources().contains("interceptors/access/AccessInterceptor.java"), "default extra source");
        check(ext.interceptors().get(0).equals("SecurityInterceptor"), "default first interceptor");
        check(ext.interceptors().contains("LogInterceptor"), "default log interceptor");
        check(!ext.interceptors().contains("SkillScopeInterceptor") && ext.extraSources().stream().noneMatch(x -> x.contains("SkillScope")),
                "the skill scope is loaded only by an application that asks for it");
    }

    static void bootDeclarativeAndEnv() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-boot-ext");
        Path extSrc = tmp.resolve("custom/MyAudit.java");
        Files.createDirectories(extSrc.getParent());
        Files.writeString(extSrc, "class MyAudit {}");

        Files.writeString(tmp.resolve("app.json"), """
                {
                  "name": "demo",
                  "kernel": {
                    "extraSources": ["custom/MyAudit.java"],
                    "interceptors": ["before:SecurityInterceptor:MyAudit"]
                  }
                }
                """);
        Files.writeString(tmp.resolve("kernel.json"), """
                {
                  "extraSources": ["interceptors/audit/AuditInterceptor.java"],
                  "interceptors": ["after:AccessInterceptor:AuditInterceptor"]
                }
                """);

        Map<String, String> env = Map.of(
                "MK8_EXTRA_SOURCES", "/opt/ent/FinOps.java",
                "MK8_EXTRA_INTERCEPTORS", "FinOpsInterceptor,before:AccessInterceptor:EnterpriseIam"
        );
        Boot.KernelExtensions ext = Boot.resolveKernelExtensions(Path.of("kernel"), tmp, env);
        check(ext.extraSources().contains(extSrc.toAbsolutePath().normalize().toString()), "resolved project-relative source: " + ext.extraSources());
        check(ext.extraSources().contains("interceptors/audit/AuditInterceptor.java"), "kernel.json source");
        check(ext.extraSources().contains(Path.of("/opt/ent/FinOps.java").normalize().toString())
                || ext.extraSources().contains("/opt/ent/FinOps.java"), "env source: " + ext.extraSources());

        List<String> ic = ext.interceptors();
        check(ic.indexOf("MyAudit") == 0, "before:SecurityInterceptor -> index 0: " + ic);
        check(ic.indexOf("EnterpriseIam") == ic.indexOf("AccessInterceptor") - 1, "before:AccessInterceptor: " + ic);
        check(ic.indexOf("AuditInterceptor") == ic.indexOf("AccessInterceptor") + 1, "after:AccessInterceptor: " + ic);
        check(ic.get(ic.size() - 1).equals("FinOpsInterceptor"), "append FinOpsInterceptor: " + ic);
    }

    static void registryUrlAndToken() throws Exception {
        String prevBase = RegistryClient.base;
        String prevTok = RegistryClient.tokenOverride;
        String prevPropUrl = System.getProperty("mk8.registry.url");
        String prevPropTok = System.getProperty("mk8.registry.token");
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> seenAuth = new AtomicReference<>();
        srv.createContext("/api/plugins", ex -> {
            seenAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "{\"items\":[]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        srv.start();
        try {
            System.setProperty("mk8.registry.url", "http://127.0.0.1:" + srv.getAddress().getPort() + "///");
            System.setProperty("mk8.registry.token", "mk8e_test_secret_token");
            check(RegistryClient.defaultBase().equals("http://127.0.0.1:" + srv.getAddress().getPort()), "trimmed trailing slashes");
            check("mk8e_test_secret_token".equals(RegistryClient.defaultToken()), "token from property");

            RegistryClient.base = RegistryClient.defaultBase();
            RegistryClient.tokenOverride = null;
            JsonNode items = RegistryClient.catalog();
            check(items.isArray(), "catalog returned array");
            check("Bearer mk8e_test_secret_token".equals(seenAuth.get()), "Authorization header sent: " + seenAuth.get());
        } finally {
            srv.stop(0);
            RegistryClient.base = prevBase;
            RegistryClient.tokenOverride = prevTok;
            if (prevPropUrl == null) System.clearProperty("mk8.registry.url"); else System.setProperty("mk8.registry.url", prevPropUrl);
            if (prevPropTok == null) System.clearProperty("mk8.registry.token"); else System.setProperty("mk8.registry.token", prevPropTok);
        }
    }

    static void auditInterceptorLossless() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-audit-test");
        KernelConfig cfg = new KernelConfig(tmp, tmp, Set.of());
        AuditInterceptor audit = new AuditInterceptor(null, cfg);
        audit.onStart();

        KernelEvent normal = KernelEvent.withCorrelation("capability.invoke",
                "{\"capability\":\"git.status\",\"apiKey\":\"sk-12345\",\"nested\":{\"password\":\"hunter2\",\"ok\":\"yes\"}}",
                "agent-1", "corr-1", "sess-1");
        KernelEvent secret = KernelEvent.withCorrelation("secret.get",
                "{\"value\":\"super-secret\"}", "vault", "corr-2", "sess-1");

        check(!audit.intercept(normal, ""), "AuditInterceptor never consumes normal event");
        check(!audit.intercept(secret, ""), "AuditInterceptor never consumes secret event");
        audit.shutdownAndFlush();

        List<String> lines = Files.readAllLines(tmp.resolve("audit.jsonl"), StandardCharsets.UTF_8);
        check(lines.size() == 2, "expected 2 lossless lines, got " + lines.size());

        JsonNode l1 = KernelEvent.MAPPER.readTree(lines.get(0));
        check("capability.invoke".equals(l1.path("type").asText()), "type recorded");
        check("[REDACTED]".equals(l1.path("payload").path("apiKey").asText()), "apiKey masked: " + l1);
        check("[REDACTED]".equals(l1.path("payload").path("nested").path("password").asText()), "nested password masked: " + l1);
        check("yes".equals(l1.path("payload").path("nested").path("ok").asText()), "non-sensitive preserved: " + l1);

        JsonNode l2 = KernelEvent.MAPPER.readTree(lines.get(1));
        check(l2.path("payload").path("redacted").asBoolean(false), "secret.* payload redacted: " + l2);
    }

    static void strictInterceptorsFailClosed() throws Exception {
        Path tmp = Files.createTempDirectory("mk8-strict-test");
        Path sock = tmp.resolve("strict.sock");
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd(
                "jbang", "Kernel.java", "--socket=" + sock, "--strict-interceptors", "NonExistentInterceptor"))
                .directory(Path.of("kernel").toAbsolutePath().toFile())
                .redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean exited = p.waitFor(45, java.util.concurrent.TimeUnit.SECONDS);
        check(exited && p.exitValue() == 1, "expected exit 1 on strict failure, got exited=" + exited + " code=" + (exited ? p.exitValue() : -1) + "\n" + out);
        check(!Files.exists(sock), "socket must NOT be created on strict fail-closed abort");
    }

    static void test(String name, ThrowingRunnable fn) {
        try {
            fn.run();
            System.out.println("  PASS  " + name);
            passed++;
        } catch (Throwable t) {
            System.out.println("  FAIL  " + name + ": " + t.getMessage());
            t.printStackTrace(System.out);
            failed++;
        }
    }

    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    @FunctionalInterface interface ThrowingRunnable { void run() throws Exception; }
}
