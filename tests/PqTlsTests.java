///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS dev.langchain4j:langchain4j:0.36.2
//DEPS dev.langchain4j:langchain4j-open-ai:0.36.2
//DEPS org.slf4j:slf4j-nop:2.0.9
//SOURCES ../helpers/PqTls.java

import dev.langchain4j.model.openai.OpenAiChatModel;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/**
 * PqTlsTests — helpers/PqTls.java against local servers that accept only one key exchange, so an
 * answer proves which one was used: "hybrid" takes X25519MLKEM768 alone, "classic" X25519 alone.
 * Each client is a process of its own (the switch is read once, at the start). No internet.
 *
 *   jbang tests/PqTlsTests.java
 */
public class PqTlsTests {

    static final String HYBRID = "X25519MLKEM768", CLASSIC = "x25519";
    static final boolean NATIVE = Runtime.version().feature() >= 27;   // Java offers the hybrid group itself
    static int passed = 0, failed = 0;
    static Path dir;
    /** Each check starts a JVM: a few at a time. */
    static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    static final List<Future<Void>> CHECKS = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        if (args.length > 0) { client(args); return; }
        dir = Files.createTempDirectory("mk8-pqtls-");
        try {
            together(() -> authority("house"), () -> authority("stranger"));    // "stranger" is never trusted
            together(() -> trust("house"),
                    () -> key("good", "localhost", "house", "-validity", "2"),
                    () -> key("other", "other.example", "house", "-validity", "2"),
                    () -> key("expired", "localhost", "house", "-startdate", "-10d", "-validity", "5"),
                    () -> key("unknown", "localhost", "stranger", "-validity", "2"));
            PqTls.enable();                                                    // here only to quiet the servers' log
            String hybrid = serve("good", HYBRID), classic = serve("good", CLASSIC);

            check("HttpClient uses the hybrid key exchange", "http", hybrid, null, true);
            check("the AI library uses the hybrid key exchange", "ai", hybrid, null, true);
            check("HttpClient: a server without it still answers (fallback)", "http", classic, null, true);
            check("the AI library: a server without it still answers (fallback)", "ai", classic, null, true);
            check("off: Java's own TLS, which a hybrid-only server refuses", "http", hybrid, "off", NATIVE);
            check("off: the AI library too", "ai", hybrid, "off", NATIVE);
            check("off: an ordinary server answers", "http", classic, "off", true);
            check("an unknown value keeps it on, and says so", "http", hybrid, "maybe", true);
            for (String bad : List.of("other", "expired", "unknown")) {
                String url = serve(bad, HYBRID);
                check("HttpClient refuses the certificate: " + bad, "http", url, null, false);
                check("the AI library refuses the certificate: " + bad, "ai", url, null, false);
            }
            for (var c : CHECKS) c.get();
        } finally {
            POOL.shutdown();
            try (var w = Files.walk(dir)) { for (Path p : w.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
        }
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── the client process ────────────────────────────────────────────────────

    static void client(String[] a) {
        try {
            String answer;
            if (a[0].equals("http")) {
                answer = PqTls.http().connectTimeout(Duration.ofSeconds(10)).build().send(
                        HttpRequest.newBuilder(URI.create(a[1])).timeout(Duration.ofSeconds(10)).build(),
                        HttpResponse.BodyHandlers.ofString()).body();
            } else {
                PqTls.enable();
                answer = OpenAiChatModel.builder().baseUrl(a[1]).apiKey("test").modelName("test").maxRetries(1)
                        .timeout(Duration.ofSeconds(10)).build().generate("hi");
            }
            System.out.println("ANSWER " + answer);
            System.exit(0);
        } catch (Throwable t) {
            while (t.getCause() != null && t.getCause() != t) t = t.getCause();
            System.out.println("REFUSED " + t);
            System.exit(3);
        }
    }

    interface Job { void run() throws Exception; }

    static void together(Job... jobs) throws Exception {
        List<Future<Void>> all = new ArrayList<>();
        for (Job j : jobs) all.add(POOL.submit(() -> { j.run(); return null; }));
        for (var f : all) f.get();
    }

    static void check(String name, String kind, String url, String setting, boolean answers) {
        CHECKS.add(POOL.submit(() -> { run(name, kind, url, setting, answers); return null; }));
    }

    static void run(String name, String kind, String url, String setting, boolean answers) throws Exception {
        var pb = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.net.preferIPv4Stack=true",                             // else OkHttp ends on ::1, and hides why it was refused
                "-Djavax.net.ssl.trustStore=" + dir.resolve("trust.p12"), "-Djavax.net.ssl.trustStorePassword=changeit",
                "-cp", System.getProperty("java.class.path"), "PqTlsTests", kind, url).redirectErrorStream(true);
        pb.environment().remove(PqTls.SWITCH);
        if (setting != null) pb.environment().put(PqTls.SWITCH, setting);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        int rc = p.waitFor();
        // A refusal must come from TLS, not from a timeout or a test that broke on its own.
        boolean ok = answers ? rc == 0 && out.contains("pong")
                : rc == 3 && out.matches("(?s).*(SSL|TlsFatal|Certificate|CertPath|handshake).*");
        if ("maybe".equals(setting)) ok &= out.contains("is not \"on\" or \"off\"");
        synchronized (CHECKS) {
            System.out.println((ok ? "  ✓ " : "  ✗ ") + name + (ok ? "" : "\n      rc=" + rc + " " + out));
            if (ok) passed++; else failed++;
        }
    }

    // ── the servers ───────────────────────────────────────────────────────────

    /** A TLS 1.3 server with that key pair, accepting only {@code group}; returns its https address. */
    static String serve(String key, String group) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(dir.resolve(key + ".p12"))) { ks.load(in, "changeit".toCharArray()); }
        var bc = new org.bouncycastle.jsse.provider.BouncyCastleJsseProvider(new org.bouncycastle.jce.provider.BouncyCastleProvider());
        var kmf = KeyManagerFactory.getInstance("PKIX", bc);
        kmf.init(ks, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS", bc);
        ctx.init(kmf.getKeyManagers(), null, null);
        var server = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getLoopbackAddress());
        SSLParameters p = server.getSSLParameters();
        p.setProtocols(new String[]{"TLSv1.3"});
        p.setNamedGroups(new String[]{group});
        server.setSSLParameters(p);
        Thread.ofPlatform().daemon().start(() -> {
            while (true) try (var s = server.accept()) { answer(s); } catch (Exception refused) { /* the client says why */ }
        });
        return "https://localhost:" + server.getLocalPort() + "/v1";
    }

    static void answer(java.net.Socket s) throws Exception {
        s.setSoTimeout(10_000);
        var in = s.getInputStream();
        var head = new StringBuilder();
        while (!head.toString().endsWith("\r\n\r\n")) { int c = in.read(); if (c < 0) return; head.append((char) c); }
        var len = java.util.regex.Pattern.compile("(?i)content-length: (\\d+)").matcher(head);
        if (len.find()) in.readNBytes(Integer.parseInt(len.group(1)));
        byte[] body = """
                {"id":"1","object":"chat.completion","created":1,"model":"test","choices":[{"index":0,"finish_reason":"stop",\
                "message":{"role":"assistant","content":"pong"}}],"usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}"""
                .getBytes(StandardCharsets.UTF_8);
        var out = s.getOutputStream();
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\nContent-Length: " + body.length + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    static void authority(String name) throws Exception {
        keytool(genkey(name, "CN=" + name, "-ext", "bc:c", "-validity", "30"));
        export(name);
    }

    /** A key pair for {@code host} whose certificate {@code authority} signs. */
    static void key(String name, String host, String authority, String... validity) throws Exception {
        keytool(genkey(name, "CN=" + host, "-validity", "30"));
        String request = dir.resolve(name + ".csr").toString(), signed = dir.resolve(name + "-signed.cer").toString();
        keytool(store(name, "-certreq", "-file", request));
        List<String> sign = store(authority, "-gencert", "-infile", request, "-outfile", signed, "-ext", "san=dns:" + host);
        sign.addAll(List.of(validity));
        keytool(sign);
        keytool(List.of("-importcert", "-noprompt", "-alias", authority, "-file", dir.resolve(authority + ".cer").toString(),
                "-keystore", dir.resolve(name + ".p12").toString(), "-storepass", "changeit"));
        keytool(store(name, "-importcert", "-noprompt", "-file", signed));
    }

    static List<String> genkey(String name, String dname, String... more) {
        List<String> a = store(name, "-genkeypair", "-keyalg", "EC", "-groupname", "secp256r1", "-storetype", "PKCS12", "-dname", dname);
        a.addAll(List.of(more));
        return a;
    }

    /** A keytool command on the entry {@code name} of the key store {@code name}. */
    static List<String> store(String name, String... command) {
        List<String> a = new ArrayList<>(List.of(command));
        a.addAll(List.of("-alias", name, "-keystore", dir.resolve(name + ".p12").toString(), "-storepass", "changeit"));
        return a;
    }

    static void export(String name) throws Exception { keytool(store(name, "-exportcert", "-file", dir.resolve(name + ".cer").toString())); }

    static void trust(String name) throws Exception {
        keytool(List.of("-importcert", "-noprompt", "-alias", name, "-file", dir.resolve(name + ".cer").toString(),
                "-keystore", dir.resolve("trust.p12").toString(), "-storetype", "PKCS12", "-storepass", "changeit"));
    }

    static void keytool(List<String> args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
        cmd.addAll(args);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) throw new IllegalStateException("keytool: " + out);
    }
}
