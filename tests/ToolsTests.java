///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/t-kiwi/system/plugin-installer/PluginInstallerTool.java
//SOURCES ../projects/t-kiwi/tools/tool-filesystem/FileSystemTool.java
//SOURCES ../projects/t-kiwi/tools/email-sender-tool/EmailSenderTool.java
//SOURCES ../projects/t-kiwi/tools/gmail/GmailTool.java
//SOURCES ../projects/t-kiwi/tools/tool-browser/BrowserTool.java
//SOURCES ../projects/t-kiwi/tools/rss-news-tool/RssNewsTool.java
//SOURCES ../projects/t-kiwi/tools/tool-datetime/DateTimeTool.java
//SOURCES ../projects/t-kiwi/tools/tool-compute/ComputeTool.java
//SOURCES ../projects/t-kiwi/tools/tool-audio/AudioTool.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * ToolsTests — the tools of projects/t-kiwi/tools/:
 *   1. contract: each tool is a JBang script tied to its plugin.json — the launch file exists and
 *      carries the JBang header, every //SOURCES resolves, every capability's triggerEvent is the
 *      event the code handles and is subscribed, every inputSchema field is read by the code, and
 *      the plugin registers and bids like the others;
 *   2. guards: public-internet-only URLs, the filesystem's private areas, the email attachment and
 *      recipient, the browser's real-browser reading (no private address, not even by a redirect),
 *      the RSS charset, the datetime zone, the compute gate (only computation) and its runs;
 *   3. regression: each tool's regression.json run by the installer's own gate on an isolated
 *      kernel (copied to tools/_tt-<name>/). These cases reach public APIs; --offline skips them,
 *      and a case that cannot reach its API (timeout, DNS, refused) counts as SKIP, not FAIL.
 *
 * Run from the repository root:   jbang tests/ToolsTests.java [--offline]
 */
public class ToolsTests {

    static final Path ROOT  = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    static final Path TOOLS = ROOT.resolve("projects/t-kiwi/tools");
    static int passed = 0, failed = 0, skipped = 0;

    public static void main(String[] args) throws Exception {
        List<Path> tools;
        try (Stream<Path> s = Files.list(TOOLS)) {
            tools = s.filter(p -> Files.isRegularFile(p.resolve("plugin.json")))
                    .filter(p -> !p.getFileName().toString().startsWith("_")).sorted().toList();
        }
        for (Path t : tools) test("contract: " + t.getFileName(), () -> contract(t));

        test("net: localhost, private, link-local and metadata addresses are refused", ToolsTests::netGuard);
        test("filesystem: runtime state is not readable, the repository is",           ToolsTests::filesystemPrivate);
        test("no plugin reads a fixed application folder (projects/Kiwi): app/ instead", ToolsTests::noFixedAppFolder);
        test("email: attachment only from workspace/, exactly one recipient",          ToolsTests::emailGuards);
        test("gmail: ids, links, search folders, labels and input checks",                ToolsTests::gmailInputs);
        test("gmail: composed mail, reply threading and recipients, forwarded parts",       ToolsTests::gmailCompose);
        test("gmail: HTML to text, unsubscribe headers, file names",                          ToolsTests::gmailParsing);
        test("browser: read announces a normal browser and refuses a private URL",     ToolsTests::browserGuards);
        if (!List.of(args).contains("--offline"))
            test("browser: read in a real browser refuses a redirect to a private address, from any thread", ToolsTests::browserRedirect);
        test("rss: decodes the charset the server or the XML declares",                ToolsTests::rssCharset);
        test("rss: the newest item date is read (RSS and Atom), so a frozen feed shows", ToolsTests::rssNewest);
        test("rss: an unreachable site is a network error, not \"no feed\"",          ToolsTests::rssUnreachable);
        test("datetime: an unknown zone is an error, not the host's time",            ToolsTests::datetimeZone);
        test("compute: the gate refuses files, network, processes, reflection and unlisted libraries", ToolsTests::computeGate);
        test("compute: a run reads its inputs, prints, saves, and reports compile errors and timeouts", ToolsTests::computeRun);
        test("audio: language codes, formats and paths are checked before any request", ToolsTests::audioInputs);

        if (List.of(args).contains("--offline")) { skipped++; System.out.println("  SKIP  regression suites (--offline)"); }
        else for (Path t : tools) regression(t);

        System.out.println("\n" + passed + " passed, " + failed + " failed, " + skipped + " skipped");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── 1. Code ↔ plugin.json ─────────────────────────────────────────────────

    static final Pattern SOURCES = Pattern.compile("(?m)^//SOURCES\\s+(\\S+)");

    static void contract(Path dir) throws Exception {
        JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(dir.resolve("plugin.json")));
        PluginInstallerTool.parseAndValidatePluginJson(pj.toString());
        List<String> problems = new ArrayList<>();
        String java = null;
        for (JsonNode c : pj.path("launch").path("command")) if (c.asText().endsWith(".java")) java = c.asText();
        if (java == null || !Files.isRegularFile(dir.resolve(java))) throw new AssertionError("launch.command names no .java file of the folder: " + java);
        String main = Files.readString(dir.resolve(java));
        if (!main.startsWith("///usr/bin/env jbang")) problems.add(java + " lacks the JBang header");
        var m = SOURCES.matcher(main);
        StringBuilder own = new StringBuilder(main);                  // the plugin's own parts (//SOURCES of its folder) read fields too
        while (m.find()) {
            Path part = dir.resolve(m.group(1)).normalize();
            if (!Files.isRegularFile(part)) problems.add("//SOURCES not found: " + m.group(1));
            else if (part.getParent().equals(dir.normalize())) own.append(Files.readString(part));
        }
        String src = own.toString();
        if (pj.path("description").asText("").isBlank()) problems.add("no description");
        Set<String> subs = texts(pj.path("subscribes")), pubs = texts(pj.path("publishes"));
        if (!subs.contains("capability.bid.request")) problems.add("does not subscribe capability.bid.request");
        for (String e : List.of("capability.register", "capability.result", "capability.error"))
            if (!pubs.contains(e)) problems.add("does not publish " + e);
        for (JsonNode cap : pj.path("capabilities")) {
            String name = cap.path("name").asText(), trigger = cap.path("triggerEvent").asText();
            if (!names(src, trigger)) problems.add(name + ": the code never handles " + trigger);
            if (!subs.contains(trigger)) problems.add(name + ": " + trigger + " is not subscribed");
            if (cap.path("description").asText("").isBlank()) problems.add(name + ": no description");
            cap.path("inputSchema").path("properties").fieldNames().forEachRemaining(f -> {
                if (!src.contains("\"" + f + "\"")) problems.add(name + ": input field " + f + " is never read");
            });
        }
        if (!problems.isEmpty()) throw new AssertionError(String.join("; ", problems));
    }

    /** The code names the event: whole ("capability.x.op"), or as a prefix constant plus its end (PREFIX + "op"). */
    static boolean names(String src, String event) {
        if (src.contains("\"" + event + "\"")) return true;
        for (int i = 1; i < event.length(); i++)
            if (src.contains("\"" + event.substring(0, i) + "\"") && src.contains("\"" + event.substring(i) + "\"")) return true;
        return false;
    }

    static Set<String> texts(JsonNode a) { Set<String> s = new HashSet<>(); a.forEach(n -> s.add(n.asText())); return s; }

    // ── 2. Guards ─────────────────────────────────────────────────────────────

    static void netGuard() throws Exception {
        for (String ip : List.of("127.0.0.1", "10.1.2.3", "192.168.0.1", "172.16.5.5", "169.254.169.254",
                "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "fe80::1"))
            check(!Net.isPublic(InetAddress.getByName(ip)), ip + " counted as public");
        check(Net.isPublic(InetAddress.getByName("93.184.215.14")), "a public address was refused");
        for (String url : List.of("http://localhost:8080/", "http://127.0.0.1/", "http://169.254.169.254/latest/meta-data/"))
            expect(SecurityException.class, () -> Net.requirePublic(URI.create(url)), url);
        expect(IllegalArgumentException.class, () -> Net.requirePublic(URI.create("file:///etc/passwd")), "file: URL");
    }

    static void filesystemPrivate() throws Exception {
        for (String p : List.of("mk8/projects/Kiwi/mind/User.md", "mk8/projects/Kiwi/data/budget.json",
                "mk8/projects/Kiwi/logs/system.log", "mk8/projects/Kiwi/scratch/steward/x.md", "mk8/.git/config", "mk8/.env",
                ROOT.resolve("projects/t-kiwi/data/approvals.json").toString()))
            expect(SecurityException.class, () -> FileSystemTool.resolveReadable(p), p);
        check(Files.isRegularFile(FileSystemTool.resolveReadable("mk8/kernel/Kernel.java")), "mk8/kernel/Kernel.java not readable");
        FileSystemTool.resolveReadable("mk8/projects/Kiwi/data/proposals/p-1/diff.txt"); // allowed (shown to the owner)
        expect(SecurityException.class, () -> FileSystemTool.resolveReadable("mk8/../../outside.txt"), "traversal");
        expect(SecurityException.class, () -> FileSystemTool.resolveReadable("../../outside.txt"), "workspace traversal");
        check(!FileSystemTool.resolveReadable("kernel/Kernel.java").startsWith(ROOT.resolve("kernel")), "a relative path is the workspace, not the repo");
        // app/: this application's own folder, whatever it is named — read-only, the same exclusions
        Path app = FileSystemTool.resolveReadable("app/agents/writer/workflow.md");
        check(app.endsWith(Path.of("agents", "writer", "workflow.md")) && app.startsWith(Workspace.PROJECT_ROOT.toRealPath()), "app/ is the project root: " + app);
        for (String p : List.of("app/mind/User.md", "app/data/budget.json", "app/logs/system.log", "app/.env"))
            expect(SecurityException.class, () -> FileSystemTool.resolveReadable(p), p);
        expect(SecurityException.class, () -> FileSystemTool.resolveReadable("app/../../outside.txt"), "app traversal");
        check(message(() -> FileSystemTool.resolve("app/x.md")).contains("read-only"), "app/ is not written");
        check(FileSystemTool.resolveReadable("workspace/app/x.md").startsWith(FileSystemTool.resolve("x.md").getParent()), "workspace/app/ is still the workspace");
    }

    /** An application may have any name: its plugins read their own files with app/…, never mk8/projects/Kiwi/… (READMEs aside). */
    static void noFixedAppFolder() throws Exception {
        Path app = ROOT.resolve("projects/t-kiwi");
        List<String> found = new ArrayList<>();
        try (Stream<Path> s = Files.walk(app)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String rel = app.relativize(p).toString().replace('\\', '/'), name = p.getFileName().toString();
                if (name.equals("README.md") || rel.matches("(logs|data|workspace|mind|scratch|areas)/.*") || !name.matches(".*\\.(md|json|java)")) continue;
                if (Files.readString(p).contains("projects/Kiwi")) found.add(rel);
            }
        }
        check(found.isEmpty(), "names projects/Kiwi: " + found);
    }

    static void emailGuards() throws Exception {
        expect(SecurityException.class, () -> EmailSenderTool.attachmentPath("../README.md"), "../README.md");
        expect(SecurityException.class, () -> EmailSenderTool.attachmentPath(ROOT.resolve("README.md").toString()), "absolute path");
        expect(IllegalArgumentException.class, () -> EmailSenderTool.attachmentPath("workspace/__no_such_file__.pdf"), "missing file");
        expect(IllegalArgumentException.class, () -> EmailSenderTool.recipient("a@example.com, b@example.com"), "two recipients");
        expect(IllegalArgumentException.class, () -> EmailSenderTool.recipient(""), "no recipient");
        expect(Exception.class, () -> EmailSenderTool.recipient("not an address"), "invalid address");
        check(EmailSenderTool.recipient("a@example.com").getAddress().equals("a@example.com"), "valid address refused");
        check(EmailSenderTool.field(KernelEvent.MAPPER.readTree("{\"emaildestino\":\"x@example.com\"}"), "to", "emaildestino")
                .equals("x@example.com"), "the former field name is not accepted");
        // the sender secret: one bare address; the error names the secret and never shows its value
        check(EmailSenderTool.sender("  me@gmail.com ").getAddress().equals("me@gmail.com"), "sender not stripped");
        for (String bad : List.of("zq@exemplo.org abcd efgh ijkl mnop", "zq@exemplo .org", "Zq <zq@exemplo.org>", "zq@exemplo.org" + (char) 0x200b + "x", "zqnobody")) {
            String why = message(() -> EmailSenderTool.sender(bad));
            check(why.contains("EMAIL_SMTP_USERNAME") && why.contains("set it again"), bad + " → " + why);
            check(!why.contains("abcd") && !why.contains("zq"), "the secret's value leaked: " + why);
        }
        check(message(() -> EmailSenderTool.sender("me@gmail.com abcd efgh")).contains("a space or a hidden character"), "no hint");
        check(EmailSenderTool.password(" abcd efgh ijkl mnop ", "smtp.gmail.com").equals("abcdefghijklmnop"), "gmail app password spaces");
        check(EmailSenderTool.password("pass word", "smtp.example.com").equals("pass word"), "another server's password changed");
    }

    static void browserGuards() {
        String ua = BrowserTool.userAgent("158.0.4370.61");
        check(ua.contains("Chrome/158.0.0.0") && !ua.contains("Headless"), ua);
        expect(SecurityException.class, () -> BrowserTool.opRead("http://127.0.0.1:9/", 100), "localhost read");
        expect(SecurityException.class, () -> BrowserTool.opRead("http://169.254.169.254/latest/meta-data/", 100), "metadata read");
        try {
            Path tmp = Files.createTempFile("mk8-dl-", ".csv");
            Files.writeString(tmp, "a;b\n1;2\n");
            List<Path> announced = new ArrayList<>();
            String previewRes = BrowserTool.finishDownload("dados/s.csv", tmp, null);
            check(previewRes.contains("preview: not sent") && announced.isEmpty(), "preview skips announce: " + previewRes);
            String normalRes = BrowserTool.finishDownload("dados/s.csv", tmp, announced::add);
            check(!normalRes.contains("preview:") && announced.size() == 1, "normal announces once: " + normalRes);
            Files.deleteIfExists(tmp);
        } catch (Exception e) { throw new AssertionError(e); }
    }

    /** Playwright's route does not see a redirect hop: the tool follows them itself and checks each. */
    static void browserRedirect() throws Exception {
        try {
            String ok = BrowserTool.opRead("https://postman-echo.com/redirect-to?url=https%3A%2F%2Fexample.com%2F", 2000);
            check(ok.contains("Example Domain") && ok.contains("URL Source: https://example.com/"), "public redirect not followed: " + ok);
            expect(SecurityException.class, () -> BrowserTool.opRead(
                    "https://postman-echo.com/redirect-to?url=http%3A%2F%2F127.0.0.1%3A9%2F", 100), "redirect to localhost");
            String[] other = new String[1];                    // a plugin handles each event on a new thread
            Thread t = Thread.ofVirtual().start(() -> {
                try { other[0] = BrowserTool.opRead("https://example.com", 500); } catch (Exception e) { other[0] = e.toString(); }
            });
            t.join(90_000);
            check(other[0] != null && other[0].contains("Example Domain"), "a read from another thread: " + other[0]);
        } finally {
            Chromium.close();
        }
    }

    static void rssCharset() {
        String xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><rss><channel><item><title>Notícia São Paulo</title></item></channel></rss>";
        byte[] latin1 = xml.getBytes(StandardCharsets.ISO_8859_1);
        check(RssNewsTool.decode(latin1, "application/rss+xml").contains("Notícia São Paulo"), "XML declaration ignored");
        check(RssNewsTool.decode(latin1, "text/xml; charset=ISO-8859-1").contains("São"), "Content-Type charset ignored");
        byte[] utf8Bom = ("﻿" + xml.replace("ISO-8859-1", "UTF-8")).getBytes(StandardCharsets.UTF_8);
        String s = RssNewsTool.decode(utf8Bom, "");
        check(s.startsWith("<?xml") && s.contains("São"), "UTF-8 with BOM");
    }

    static void rssNewest() {
        var frozen = List.<Map<String, String>>of(Map.of("pubDate", "Tue, 04 Apr 2023 01:08:44 GMT"),
                Map.of("pubDate", "Wed, 05 Apr 2023 22:50:25 GMT"), Map.of("title", "no date"));
        check("2023-04-05T22:50:25Z".equals(String.valueOf(RssNewsTool.newest(frozen))), "RFC 1123 dates: " + RssNewsTool.newest(frozen));
        check(RssNewsTool.newest(frozen).isBefore(java.time.Instant.now().minus(RssNewsTool.STALE_AFTER)), "2023 feed not stale");
        check(RssNewsTool.parseDate("2026-12-01T10:00:00-03:00") != null, "Atom ISO-8601 date");
        check(RssNewsTool.parseDate("Mon, 1 Dec 2026 10:00:00 +0000") != null, "numeric offset");
        check(RssNewsTool.newest(List.of(Map.of("pubDate", "yesterday"))) == null, "an unparsable date must not mark stale");
    }

    static void rssUnreachable() {
        String timeout = RssNewsTool.unreachable("https://hnrss.org/frontpage", new java.net.http.HttpTimeoutException("request timed out"));
        check(timeout.contains("timed out") && timeout.contains("not a missing feed") && timeout.contains("Try again"), timeout);
        check(RssNewsTool.unreachable("https://x.example", new java.net.ConnectException("Connection refused")).contains("Connection refused"),
                "the network reason is kept");
    }

    static void datetimeZone() throws Exception {
        check(answer(DateTimeTool::handle, "tool.datetime.now", "{\"timezone\":\"Sao Paulo\"}").contains("capability.error"),
                "an unknown zone was answered");
        check(answer(DateTimeTool::handle, "tool.datetime.now", "{\"timezone\":\"Asia/Tokyo\"}").contains("+09:00"),
                "Asia/Tokyo not answered");
    }

    static void audioInputs() {
        check(AudioTool.iso639("pt-br").equals("pt") && AudioTool.iso639("pt_BR").equals("pt") && AudioTool.iso639("EN").equals("en")
                && AudioTool.iso639("").isEmpty() && AudioTool.iso639("xyz").isEmpty() && AudioTool.iso639(null).isEmpty(), "language codes");
        check(AudioTool.format(Path.of("v.oga")).equals("ogg") && AudioTool.format(Path.of("a.MP3")).equals("mp3")
                && AudioTool.format(Path.of("r.m4a")).equals("m4a"), "formats");
        for (Runnable bad : List.<Runnable>of(() -> AudioTool.format(Path.of("x.txt")), () -> AudioTool.within("../x.mp3", "output"),
                () -> AudioTool.within(Path.of("x.mp3").toAbsolutePath().toString(), "output"), () -> AudioTool.target("fala.wav"), () -> AudioTool.within(" ", "file")))
            try { bad.run(); check(false, "should refuse"); } catch (IllegalArgumentException | SecurityException expected) {}
        check(AudioTool.target("workspace/resumo.mp3").endsWith("resumo.mp3"), "workspace/ prefix accepted");
    }

    static void computeGate() {
        String[] refused = {
            "IO.println(Files.readString(Path.of(\"x\")));",
            (char) 92 + "u0046iles.size(null);",                       // a unicode escape is read as javac reads it
            "IO.println(java.net.InetAddress.getLocalHost());",
            "new java.io.FileWriter(\"x\").write(1);",
            "Runtime.getRuntime().exec(\"cmd\");",
            "new ProcessBuilder(\"cmd\").start();",
            "IO.println(System.getenv(\"OPENROUTER_API_KEY\"));",
            "IO.println(System.getProperty(\"user.home\"));",
            "IO.println(String.class.getClassLoader());",
            "IO.println(Class.forName(\"java.io.File\"));",
            "IO.println(Object.class.getResource(\"/\"));",
            "IO.println(In.JSON.getTypeFactory().constructFromCanonical(\"java.io.File\"));",
            "In.JSON.activateDefaultTyping(null);",
            "import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator;\nIO.println(1);",
            "//DEPS org.jsoup:jsoup:1.17.2\nIO.println(1);",
            "//SOURCES ../x.java\nIO.println(1);",
            "import module java.net.http;\nIO.println(1);",
            "Thread.ofVirtual().start(() -> {});",
        };
        for (String code : refused)
            expect(SecurityException.class, () -> ComputeTool.gate(ComputeTool.program(code)), code);
        for (String code : List.of(
                "IO.println(new BigDecimal(\"2340\").multiply(new BigDecimal(\"0.15\")));",
                "// Files, Socket and Runtime in a comment\nIO.println(\"Path and Files in a string\");",
                "//DEPS org.apache.commons:commons-math3:3.6.1\nimport org.apache.commons.math3.stat.descriptive.DescriptiveStatistics;\nIO.println(new DescriptiveStatistics(new double[]{1}).getMean());",
                "record P(String d, double v) {}\nvoid main() { IO.println(List.of(new P(\"a\", 1)).size()); }"))
            ComputeTool.gate(ComputeTool.program(code));
        check(ComputeTool.program("IO.println(1);").contains("void main() throws Exception {"), "statements are not wrapped");
        check(!ComputeTool.program("void main() { IO.println(1); }").contains("throws Exception"), "a main was wrapped again");
    }

    static void computeRun() throws Exception {
        Path runs = Files.createTempDirectory("compute-runs"), scratch = Files.createTempDirectory("compute-scratch");
        Path oldDir = ComputeTool.DIR, oldScratch = ComputeTool.SCRATCH;
        int oldTimeout = ComputeTool.TIMEOUT_S;
        try {
            ComputeTool.DIR = runs;
            ComputeTool.SCRATCH = scratch;                     // the steward reads and writes its scratch: the owner's workspace is untouched
            Path mine = Files.createDirectories(scratch.resolve("steward/dados"));
            Files.writeString(mine.resolve("btc.json"), "[[1,\"60500\"],[2,\"51000\"],[3,\"43000\"]]");
            Files.writeString(mine.resolve("v.csv"), "dia;valor\nseg;3\nter;5\n");
            String r = ComputeTool.compute(KernelEvent.MAPPER.readTree("""
                    {"code": "var a = In.json(\\"dados/btc.json\\"); double f = a.get(0).get(1).asDouble(), l = a.get(a.size() - 1).get(1).asDouble();\\nIO.println(String.format(Locale.ROOT, \\"%.2f%%\\", (l - f) / f * 100));\\nIO.println(In.csv(\\"dados/v.csv\\").get(1).get(\\"valor\\"));",
                     "inputs": ["dados/btc.json", "dados/v.csv"], "output": "res.txt"}"""), "steward");
            check(r.contains("-28.93%") && r.contains("5") && r.contains("saved what it printed to res.txt"), r);
            check(Files.readString(scratch.resolve("steward/res.txt")).startsWith("-28.93%"), "output not saved in the scratch");
            try (var l = Files.list(runs)) { check(l.count() == 1, "the run is not kept in its folder"); }

            String err = message(() -> ComputeTool.compute(KernelEvent.MAPPER.readTree("{\"code\": \"IO.println(1 +);\"}"), "steward"));
            check(err.startsWith("compile error:") && err.contains("Main.java:2") && !err.contains(runs.toString()), err);
            err = message(() -> ComputeTool.compute(KernelEvent.MAPPER.readTree("{\"code\": \"IO.println(In.text(\\\"../Main.java\\\"));\"}"), "steward"));
            check(err.contains("not an input of this run"), err);
            ComputeTool.TIMEOUT_S = 3;
            err = message(() -> ComputeTool.compute(KernelEvent.MAPPER.readTree("{\"code\": \"while (true) {}\"}"), "steward"));
            check(err.startsWith("timed out"), err);
        } finally {
            ComputeTool.DIR = oldDir;
            ComputeTool.SCRATCH = oldScratch;
            ComputeTool.TIMEOUT_S = oldTimeout;
            ComputeTool.deleteTree(runs);
            ComputeTool.deleteTree(scratch);
        }
    }

    // ── Gmail ─────────────────────────────────────────────────────────────────

    static void gmailInputs() throws Exception {
        check(GmailTool.messageId("18c2f0a1b2c3d4e5") == Long.parseUnsignedLong("18c2f0a1b2c3d4e5", 16), "hex id");
        check(GmailTool.messageId("https://mail.google.com/mail/u/0/#inbox/18C2F0A1B2C3D4E5") == Long.parseUnsignedLong("18c2f0a1b2c3d4e5", 16), "id from a pasted link");
        check(GmailTool.hex(GmailTool.messageId("ffffffffffffffff")).equals("ffffffffffffffff"), "unsigned round trip");
        for (String bad : List.of("", "not-an-id", "12345", "zz2f0a1b2c3d4e5z"))
            expect(IllegalArgumentException.class, () -> GmailTool.messageId(bad), "id '" + bad + "'");
        check(GmailTool.folderFor("in:trash from:x").equals("\\Trash"), "in:trash searches the bin");
        check(GmailTool.folderFor("IN:SPAM").equals("\\Junk"), "in:spam searches spam");
        check(GmailTool.folderFor("is:unread in:inbox").equals("\\All"), "default: All Mail");
        check(GmailTool.folderFor("subject:\"in:trashcan\"").equals("\\All"), "a word that only starts like in:trash");
        for (String bad : List.of("\\Inbox", "[Gmail]/Trash", "INBOX", "a*b", "x%"))
            expect(IllegalArgumentException.class, () -> GmailTool.userLabel(bad), "label " + bad);
        check(GmailTool.userLabel("Finance/Bills").equals("Finance/Bills"), "nested user label refused");
        check(GmailTool.list(KernelEvent.MAPPER.readTree("\"a, b ,,c\"")).equals(List.of("a", "b", "c")), "comma list");
        check(GmailTool.list(KernelEvent.MAPPER.readTree("[\"a\",\" \",\"b\"]")).equals(List.of("a", "b")), "array list");
        JsonNode none = KernelEvent.MAPPER.readTree("{}");
        check(GmailTool.number(none, "max", 15, 1, 50) == 15 && GmailTool.number(KernelEvent.MAPPER.readTree("{\"max\":999}"), "max", 15, 1, 50) == 50, "max clamped");
        // organize validates everything before touching the account (no vault here)
        check(message(() -> GmailTool.organize(KernelEvent.MAPPER.readTree("{\"action\":\"archive\"}"), null, null)).contains("either 'ids' or 'query'"), "neither ids nor query");
        check(message(() -> GmailTool.organize(KernelEvent.MAPPER.readTree("{\"query\":\"x\",\"action\":\"delete\"}"), null, null)).contains("unknown action"), "permanent delete is not an action");
        check(message(() -> GmailTool.organize(KernelEvent.MAPPER.readTree("{\"query\":\"x\"}"), null, null)).contains("nothing to do"), "no change asked");
        check(message(() -> GmailTool.organize(KernelEvent.MAPPER.readTree("{\"query\":\"x\",\"addLabels\":[\"\\\\Inbox\"]}"), null, null)).contains("not a user label"), "system label as a user label");
        expect(SecurityException.class, () -> GmailTool.workspaceFiles(KernelEvent.MAPPER.readTree("[\"../README.md\"]")), "attachment outside workspace/");
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 21; i++) many.append("p").append(i).append("@example.com,");
        GmailTool.Outgoing o = new GmailTool.Outgoing();
        o.to = GmailTool.addresses(KernelEvent.MAPPER.getNodeFactory().textNode(many.toString()));
        expect(IllegalArgumentException.class, () -> GmailTool.checkRecipients(o), "21 recipients");
        expect(Exception.class, () -> GmailTool.addresses(KernelEvent.MAPPER.getNodeFactory().textNode("not an address")), "invalid address");
        check(Gmail.address("  me@gmail.com\u200b ").equals("me@gmail.com"), "hidden character in the secret not cleaned");
        check(message(() -> Gmail.address("me@gmail.com abcd")).contains("EMAIL_SMTP_USERNAME") && !message(() -> Gmail.address("me@gmail.com abcd")).contains("abcd"), "the error shows the secret's value");
    }

    static void gmailCompose() throws Exception {
        var session = jakarta.mail.Session.getInstance(new Properties());
        var me = new Gmail.Account("me@gmail.com", "x");
        // A received message: from Ana, to me and Bob, cc Carol, with a Reply-To.
        var orig = new jakarta.mail.internet.MimeMessage(session);
        orig.setFrom(new jakarta.mail.internet.InternetAddress("Ana <ana@example.com>"));
        orig.setRecipients(jakarta.mail.Message.RecipientType.TO, "Me <ME@gmail.com>, bob@example.com");
        orig.setRecipients(jakarta.mail.Message.RecipientType.CC, "carol@example.com");
        orig.setSubject("Plans");
        orig.setHeader("Message-ID", "<m2@example.com>");
        orig.setHeader("References", "<m0@example.com>\r\n <m1@example.com>");
        orig.setText("See you at 8.\nBring the map.");
        orig.saveChanges();
        orig.setHeader("Message-ID", "<m2@example.com>");

        var r = GmailTool.replyTo(orig, me, false);
        check(r.to.size() == 1 && r.to.get(0).getAddress().equals("ana@example.com") && r.cc.isEmpty(), "reply goes to the sender only: " + r.to);
        var all = GmailTool.replyTo(orig, me, true);
        check(all.cc.stream().map(a -> a.getAddress()).toList().equals(List.of("bob@example.com", "carol@example.com")), "reply-all keeps the others, never me: " + all.cc);
        orig.setReplyTo(jakarta.mail.internet.InternetAddress.parse("list@example.com"));
        check(GmailTool.replyTo(orig, me, false).to.get(0).getAddress().equals("list@example.com"), "Reply-To wins");
        var mine = new jakarta.mail.internet.MimeMessage(session);
        mine.setFrom(new jakarta.mail.internet.InternetAddress("me@gmail.com"));
        mine.setRecipients(jakarta.mail.Message.RecipientType.TO, "dan@example.com");
        check(GmailTool.replyTo(mine, me, false).to.get(0).getAddress().equals("dan@example.com"), "replying to my own message goes to its recipients");

        GmailTool.threading(orig, r);
        check(r.inReplyTo.equals("<m2@example.com>") && r.references.equals("<m0@example.com> <m1@example.com> <m2@example.com>"), "threading headers: " + r.references);
        check(GmailTool.prefixed("Re: ", "RE: Plans").equals("RE: Plans") && GmailTool.prefixed("Re: ", "Plans").equals("Re: Plans"), "Re: prefix");
        check(GmailTool.quote("a\nb").equals("> a\n> b"), "quote");

        r.subject = "Re: Plans";
        r.text = "ok";
        var msg = GmailTool.compose(session, me, r);
        check(msg.getHeader("In-Reply-To")[0].equals("<m2@example.com>"), "In-Reply-To missing");
        check(msg.getContent() instanceof String s && s.equals("ok"), "plain reply is a single text part");

        // HTML + a carried attachment (as forward does): mixed[alternative[plain, html], file]
        var part = new jakarta.mail.internet.MimeBodyPart();
        part.setText("col1;col2", "UTF-8");
        part.setFileName("data.csv");
        var f = new GmailTool.Outgoing();
        f.to = r.to;
        f.subject = "Fwd: Plans";
        f.html = "<p>Hello <b>there</b></p>";
        f.carried = List.of(part);
        var fwd = GmailTool.compose(session, me, f);
        var bytes = new ByteArrayOutputStream();
        fwd.writeTo(bytes);
        var back = new jakarta.mail.internet.MimeMessage(session, new java.io.ByteArrayInputStream(bytes.toByteArray()));
        var c = Gmail.content(back);
        check(c.text.equals("Hello there"), "text of an HTML message: '" + c.text + "'");
        check(c.attachments.size() == 1 && c.attachments.get(0).getFileName().equals("data.csv"), "forwarded attachment lost");
    }

    static void gmailParsing() throws Exception {
        String t = Gmail.htmlToText("<html><head><style>p{}</style></head><body><p>Hi&nbsp;Ana,</p><div>line one<br>line two</div><script>x()</script><table><tr><td>a</td><td>b</td></tr></table></body></html>");
        check(t.equals("Hi Ana,\nline one\nline two\na b"),"html to text: '" + t + "'");
        check(Gmail.htmlToText("").isEmpty(), "empty html");

        var u = GmailTool.Unsubscribe.parse(new String[]{"<mailto:leave@list.example.com?subject=stop%20please>,\r\n <https://list.example.com/u/123>"},
                new String[]{"List-Unsubscribe=One-Click"});
        check(u.oneClick() && u.https().equals("https://list.example.com/u/123") && u.mailto().startsWith("mailto:leave@"), "unsubscribe header: " + u);
        var m = GmailTool.Unsubscribe.mailto(u.mailto());
        check(m.to.get(0).getAddress().equals("leave@list.example.com") && m.subject.equals("stop please"), "mailto: " + m.subject);
        var plain = GmailTool.Unsubscribe.parse(new String[]{"<http://insecure.example.com/u>"}, null);
        check(plain.https() == null && plain.mailto() == null && !plain.oneClick(), "an http (not https) link is never used");
        check(!GmailTool.Unsubscribe.parse(new String[]{"<https://x.example.com/u>"}, null).oneClick(), "one-click needs List-Unsubscribe-Post");

        check(GmailTool.safeFileName("../../etc/passwd", 0).equals("passwd"), "folders in a file name");
        check(GmailTool.safeFileName("=?UTF-8?Q?relat=C3=B3rio.pdf?=", 0).equals("relatório.pdf"), "encoded file name");
        check(GmailTool.safeFileName("a<b>:c?.txt", 0).equals("a_b__c_.txt"), "reserved characters");
        check(GmailTool.safeFileName(null, 2).equals("attachment-3"), "no name");
        check(GmailTool.safeFileName("x".repeat(200) + ".pdf", 0).length() == 120 && GmailTool.safeFileName("x".repeat(200) + ".pdf", 0).endsWith(".pdf"), "long name keeps its extension");
        String snip = Gmail.snippet("( https://x.example.com/abc ) Hello,   Ana. " + "word ".repeat(60));
        check(snip.startsWith("Hello, Ana. word") && snip.endsWith("…") && snip.length() <= 181 && !snip.contains("more characters"), "snippet: " + snip);
        check(GmailTool.Normalizer.slug("Relatório: Março/2026!").equals("relatorio-marco-2026"), "slug");
    }

    static String message(Body b) {
        try { b.run(); return "(no error)"; } catch (Throwable t) { return String.valueOf(t.getMessage()); }
    }

    interface Handler { void handle(String json, java.io.OutputStream out) throws Exception; }

    static String answer(Handler h, String capability, String input) throws Exception {
        String payload = "{\"name\":\"" + capability + "\",\"input\":" + input + "}";
        String json = KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation(
                "capability." + capability, payload, "test", "corr-1", null));
        var out = new ByteArrayOutputStream();
        h.handle(json, out);
        return out.toString(StandardCharsets.UTF_8);
    }

    // ── 3. Regression suites through the installer's gate ─────────────────────

    /** A regression case that could not reach its public API at all: the network, not the tool. */
    static final java.util.regex.Pattern NETWORK = java.util.regex.Pattern.compile(
            "(?i)network problem|could not reach|timed out|UnknownHost|connection (refused|reset)");

    static void regression(Path tool) {
        String name = tool.getFileName().toString();
        Path dest = TOOLS.resolve("_tt-" + name);
        try {
            var cases = PluginInstallerTool.loadSuite(tool);
            if (cases.isEmpty()) { skipped++; System.out.println("  SKIP  regression: " + name + " (no regression.json)"); return; }
            JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(tool.resolve("plugin.json")));
            String javaFile = null;
            for (var c : pj.path("launch").path("command")) if (c.asText().endsWith(".java")) javaFile = c.asText();
            PluginInstallerTool.deleteDirectory(dest);
            PluginInstallerTool.copyDir(tool, dest);
            PluginInstallerTool.prebuild(dest, javaFile, null);
            pass("regression: " + name + " — " + PluginInstallerTool.smokeGate(ROOT, dest, pj, null, cases, cases.size(), null));
        } catch (Throwable t) {
            String why = String.valueOf(t.getMessage());
            if (NETWORK.matcher(why).find()) {   // the public API, not the tool: say so, don't fail the suite
                skipped++; System.out.println("  SKIP  regression: " + name + " (network: " + why + ")");
            } else {
                failed++; System.out.println("  FAIL  regression: " + name + " → " + why);
            }
        } finally {           // on Windows the stopped plugin may still hold its folder for a moment
            for (int i = 0; i < 20 && Files.exists(dest); i++) {
                try { PluginInstallerTool.deleteDirectory(dest); } catch (Exception ignored) {}
                if (Files.exists(dest)) try { Thread.sleep(250); } catch (InterruptedException e) { break; }
            }
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try { b.run(); pass(name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t.getMessage()); }
    }

    static void expect(Class<? extends Throwable> type, Body b, String what) {
        try { b.run(); }
        catch (Throwable t) { if (type.isInstance(t)) return; throw new AssertionError(what + ": expected " + type.getSimpleName() + ", got " + t); }
        throw new AssertionError(what + ": expected " + type.getSimpleName() + ", nothing thrown");
    }

    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static void pass(String what) { passed++; System.out.println("  PASS  " + what); }
}
