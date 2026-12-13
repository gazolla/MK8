///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../helpers/Plugins.java
//SOURCES ../helpers/RegistryClient.java

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * GeneratorTests — what `jbang mk8 new` builds on: the app template (launcher/template/) and the
 * package cache (RegistryClient.cachedBundle). mk8.tools is a local fake server; no network.
 *
 *   jbang tests/GeneratorTests.java      (from the MK8 root)
 */
public class GeneratorTests {

    static int passed = 0, failed = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body body) {
        try { body.run(); System.out.println("  PASS  " + name); passed++; }
        catch (Throwable t) { System.out.println("  FAIL  " + name + " -> " + t); failed++; }
    }
    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }
    static <T extends Throwable> T expectThrows(Class<T> type, Body body) {
        try { body.run(); }
        catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError("expected " + type.getSimpleName() + ", got " + t);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    static final Path ROOT = Path.of("").toAbsolutePath();

    public static void main(String[] args) throws Exception {
        test("template: Kiwi's Start.java and guaranteed helpers are the template's", GeneratorTests::templateMatchesKiwi);
        test("cache: downloaded once and checked, then served from disk with no network", GeneratorTests::cacheRoundTrip);
        test("cache: an altered zip is removed — offline an error, online fetched again", GeneratorTests::cacheTampered);
        test("cache: offline and not cached is an error; a bad checksum caches nothing", GeneratorTests::cacheRefusals);
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static String text(Path p) throws Exception { return Files.readString(p).replace("\r\n", "\n"); }

    static void templateMatchesKiwi() throws Exception {
        Path t = ROOT.resolve("launcher/template"), kiwi = ROOT.resolve("projects/Kiwi");
        String start = text(t.resolve("Start.java"));
        check(start.contains("__APP__"), "the template names its app with __APP__");
        check(start.replace("__APP__", "Kiwi").equals(text(kiwi.resolve("Start.java"))), "Kiwi's Start.java is the template with its name");
        for (String h : List.of("KernelClient", "SecretClient", "Net", "Workspace"))
            check(text(t.resolve("helpers/" + h + ".java")).equals(text(kiwi.resolve("helpers/" + h + ".java"))), h + ".java differs from Kiwi's");
    }

    // ── fake mk8.tools ────────────────────────────────────────────────────────

    record Fake(HttpServer server, AtomicInteger downloads, Map<String, String> sha) {
        void stop() { server.stop(0); }
    }

    /** Serves x-tool 1.0.0; {@code shaOverride} (non-null) is what the catalog claims instead of the real hash. */
    static Fake fake(byte[] zip, String shaOverride) throws Exception {
        String real = RegistryClient.sha256(zip);
        String listed = shaOverride == null ? real : shaOverride;
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger n = new AtomicInteger();
        s.createContext("/api/plugins/x-tool", ex -> {
            byte[] b;
            if (ex.getRequestURI().getPath().endsWith("/download")) {
                n.incrementAndGet();
                ex.getResponseHeaders().add("X-Checksum-Sha256", real);
                b = zip;
            } else {
                b = ("{\"id\":\"x-tool\",\"version\":{\"version\":\"1.0.0\",\"sha256\":\"" + listed + "\"},"
                        + "\"versions\":[{\"version\":\"1.0.0\",\"sha256\":\"" + listed + "\"}]}").getBytes(StandardCharsets.UTF_8);
            }
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        s.start();
        RegistryClient.base = "http://127.0.0.1:" + s.getAddress().getPort();
        return new Fake(s, n, Map.of("real", real));
    }

    static byte[] zip() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            z.putNextEntry(new ZipEntry("plugin.json"));
            z.write("{\"id\":\"x-tool\",\"version\":\"1.0.0\",\"type\":\"tool\"}".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        return b.toByteArray();
    }

    static void cacheRoundTrip() throws Exception {
        Path dir = Files.createTempDirectory("mk8cache");
        byte[] zip = zip();
        Fake f = fake(zip, null);
        try {
            check(Arrays.equals(RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", false), zip), "the downloaded zip");
            check(f.downloads().get() == 1, "downloaded once");
            check(Files.readString(dir.resolve("x-tool-1.0.0.sha256")).strip().equals(f.sha().get("real")), "its hash kept beside it");
            check(Arrays.equals(RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", false), zip) && f.downloads().get() == 1, "served from the cache");
        } finally { f.stop(); }
        check(Arrays.equals(RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", true), zip), "offline, server down: from the cache");
    }

    static void cacheTampered() throws Exception {
        Path dir = Files.createTempDirectory("mk8cache");
        byte[] zip = zip();
        Fake f = fake(zip, null);
        try {
            RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", false);
            Files.write(dir.resolve("x-tool-1.0.0.zip"), "not the package".getBytes(StandardCharsets.UTF_8));
            var e = expectThrows(SecurityException.class, () -> RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", true));
            check(e.getMessage().contains("altered") && !Files.exists(dir.resolve("x-tool-1.0.0.zip")), "removed: " + e.getMessage());
            Files.write(dir.resolve("x-tool-1.0.0.zip"), "not the package".getBytes(StandardCharsets.UTF_8));
            Files.writeString(dir.resolve("x-tool-1.0.0.sha256"), f.sha().get("real"));
            check(Arrays.equals(RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", false), zip) && f.downloads().get() == 2, "online: fetched again");
        } finally { f.stop(); }
    }

    static void cacheRefusals() throws Exception {
        Path dir = Files.createTempDirectory("mk8cache");
        var e = expectThrows(java.io.IOException.class, () -> RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", true));
        check(e.getMessage().contains("not in the cache"), e.getMessage());
        expectThrows(IllegalArgumentException.class, () -> RegistryClient.cachedBundle(dir, "../x", "1.0.0", true));
        Fake f = fake(zip(), "0".repeat(64));
        try {
            expectThrows(SecurityException.class, () -> RegistryClient.cachedBundle(dir, "x-tool", "1.0.0", false));
            try (var l = Files.list(dir)) { check(l.findAny().isEmpty(), "nothing cached after a bad checksum"); }
        } finally { f.stop(); }
    }
}
