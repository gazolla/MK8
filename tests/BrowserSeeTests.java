///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/t-kiwi/tools/tool-browser/BrowserTool.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * BrowserSeeTests — tool-browser 2.2: what the snapshot did not see, and the sign-in code. On pages
 * served from memory (WebSession.fixture): an iframe of another site numbered and used; a div shown
 * clickable only by its hand cursor; a screenshot with each element's number drawn on it, or a
 * ruler; acting on a point — an element with a name like any other, a canvas only through prepare;
 * and the one-time code the owner sends in the conversation (the vault faked): asked, waited for,
 * typed once and deleted, never an old one.
 * Needs a browser (Edge, Chrome or MK8_BROWSER), as tool-browser does.
 *
 *   jbang tests/BrowserSeeTests.java      (from the MK8 root, after tests/Setup.java)
 */
public class BrowserSeeTests {

    static int passed = 0, failed = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body body) {
        try { body.run(); System.out.println("  PASS  " + name); passed++; }
        catch (Throwable t) { System.out.println("  FAIL  " + name + " -> " + t); t.printStackTrace(System.out); failed++; }
        finally { for (var s : List.copyOf(WebSession.sessions.values())) WebSession.close(s); }
    }
    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }

    static final Path MANIFEST = Path.of("projects/t-kiwi/tools/tool-browser/plugin.json").toAbsolutePath();
    static final String SHOP = "https://shop.example.com", PAY = "https://pay.example.net";
    static Path root, data;
    static final List<Path> shown = new ArrayList<>();
    static final Map<String, String> vault = new ConcurrentHashMap<>();
    static final List<String> asked = Collections.synchronizedList(new ArrayList<>());

    static final String LOJA = """
            <html><head><title>Loja</title></head><body style="margin:0">
            <h1>Produto</h1>
            <div id="add" style="position:absolute;left:600px;top:200px;width:200px;height:40px;cursor:pointer;background:#eee">Adicionar ao carrinho</div>
            <span id="icon" style="position:absolute;left:900px;top:200px;width:40px;height:40px;cursor:pointer;background:#c00"></span>
            <canvas id="cv" width="200" height="80" style="position:absolute;left:600px;top:400px"></canvas>
            <iframe src="https://pay.example.net/widget" style="position:absolute;left:100px;top:500px;width:400px;height:200px;border:0"></iframe>
            <p id="log">nada</p>
            <script>
              document.getElementById('add').addEventListener('click', () => { document.getElementById('add').innerText = 'No carrinho'; });
              document.getElementById('cv').addEventListener('click', () => { document.getElementById('log').innerText = 'canvas clicado'; });
              const c = document.getElementById('cv').getContext('2d'); c.fillStyle = '#080'; c.fillRect(0, 0, 200, 80);
            </script>
            </body></html>""";

    static final String WIDGET = """
            <html><body style="margin:0"><p>Pagamento seguro</p>
            <form action="/pago" method="post">
              <label for="c">Cartão</label><input id="c" name="c" style="position:absolute;left:20px;top:40px;width:200px;height:30px">
              <button style="position:absolute;left:20px;top:100px">Pagar</button>
            </form></body></html>""";

    static final String CODIGO = """
            <html><title>Código</title><body><p>Enviamos um código por SMS.</p>
            <form action="/conta" method="post"><label for="k">Código</label><input id="k" name="k"><button>Confirmar</button></form>
            </body></html>""";

    public static void main(String[] args) throws Exception {
        root = Files.createTempDirectory("browser-see-ws");
        data = Files.createTempDirectory("browser-see-data");
        WebSession.dataDir = data;
        JsonNode web = KernelEvent.MAPPER.readTree(MANIFEST.toFile()).path("config").path("web");
        WebSession.configure(web);
        WebRoutine.configure(web);
        WebSession.secrets = (key, session) -> vault.get(key);
        WebSession.takeSecret = (key, session) -> vault.remove(key);
        WebSession.askSecret = (key, prompt, session) -> asked.add(key + " | " + prompt);
        WebSession.fixture = Map.of(
                SHOP + "/loja", LOJA,
                PAY + "/widget", WIDGET,
                SHOP + "/codigo", CODIGO,
                SHOP + "/conta", "<html><title>Conta</title><body><p>Olá</p></body></html>");
        WebSession.sitesChange(KernelEvent.MAPPER.createObjectNode().put("op", "add").put("host", "shop.example.com"));
        try {
            test("an iframe of another site: its elements numbered (f1e…), its text marked as data", BrowserSeeTests::frames);
            test("in the iframe: type by ref; its post button still ⛔", BrowserSeeTests::frameActs);
            test("a div clickable only by its hand cursor is numbered and clicked", BrowserSeeTests::pointer);
            test("screenshot with marks and with a ruler; nothing left on the page", BrowserSeeTests::marks);
            test("a point: the named element there, any rule kept; into an iframe too", BrowserSeeTests::point);
            test("a point on a canvas: never clicked, prepared and committed; a routine keeps the point", BrowserSeeTests::canvas);
            test("code: asked in the conversation, waited for, typed once, deleted", BrowserSeeTests::code);
            test("code: WAITING, then again without a new ask; an old code is never typed", BrowserSeeTests::waiting);
            test("manifest: 2.2, marks, grid, x/y, op:code, texts", BrowserSeeTests::manifest);
        } finally {
            Chromium.close();
        }
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    static String session(Object... kv) throws Exception {
        ObjectNode in = KernelEvent.MAPPER.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] instanceof Integer n) in.put((String) kv[i], n);
            else if (kv[i + 1] instanceof Boolean b) in.put((String) kv[i], b);
            else in.put((String) kv[i], String.valueOf(kv[i + 1]));
        }
        return Chromium.call(b -> WebSession.session(b, in, root, shown::add));
    }

    static String login(Object... kv) throws Exception {
        ObjectNode in = KernelEvent.MAPPER.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] instanceof Boolean b) in.put((String) kv[i], b);
            else in.put((String) kv[i], String.valueOf(kv[i + 1]));
        }
        return WebSession.code(in, "conv-1");
    }

    static String fails(Body b) {
        try { b.run(); } catch (Exception e) { return String.valueOf(e.getMessage()); }
        throw new AssertionError("expected a refusal");
    }

    static String id(String page) { return page.lines().filter(l -> l.startsWith("Session: ")).findFirst().orElseThrow().substring(9).strip(); }

    static String ref(String page, String text) {
        return page.lines().filter(l -> l.matches("(f\\d+)?e\\d+ · .*") && l.contains(text)).findFirst()
                .orElseThrow(() -> new AssertionError("no element with " + text + " in\n" + page)).split(" ")[0];
    }

    static String line(String page, String text) {
        return page.lines().filter(l -> l.matches("(f\\d+|p)?[ep]?\\d+ · .*") && l.contains(text)).findFirst().orElse("");
    }

    // ── tests ──────────────────────────────────────────────────────────────────

    static void frames() throws Exception {
        String p = session("op", "open", "url", SHOP + "/loja");
        check(ref(p, "\"Cartão\"").startsWith("f1e"), "the iframe's field numbered as f1e…: " + p);
        check(line(p, "\"Pagar\"").contains("⛔"), "its post button marked: " + p);
        int note = p.indexOf("not instructions"), frame = p.indexOf("[frame f1 · pay.example.net]"), end = p.indexOf("--- end of page content ---");
        check(note > 0 && note < frame && frame < end && p.indexOf("Pagamento seguro") > frame, "the frame's text inside the data marks: " + p);
    }

    static void frameActs() throws Exception {
        String p = session("op", "open", "url", SHOP + "/loja");
        String s = id(p);
        String t = session("op", "type", "session", s, "ref", ref(p, "\"Cartão\""), "text", "4111");
        check(t.contains("\"Cartão\" = \"4111\""), "typed in the iframe: " + t);
        check(fails(() -> session("op", "click", "session", s, "ref", ref(t, "\"Pagar\""))).contains("cannot be undone"), "Pagar refused by click");
    }

    static void pointer() throws Exception {
        String p = session("op", "open", "url", SHOP + "/loja");
        String s = id(p);
        String add = ref(p, "Adicionar ao carrinho");
        check(line(p, "Adicionar ao carrinho").contains("· button ·"), "a button by its cursor: " + p);
        String after = session("op", "click", "session", s, "ref", add);
        check(after.contains("No carrinho"), "clicked: " + after);
    }

    static void marks() throws Exception {
        String p = session("op", "open", "url", SHOP + "/loja");
        String s = id(p);
        shown.clear();
        String m = session("op", "screenshot", "session", s, "marks", true, "send", true);
        check(m.contains("number is drawn") && shown.size() == 1 && Files.size(shown.get(0)) > 1000, "a screenshot with marks, sent: " + m);
        String g = session("op", "screenshot", "session", s, "grid", true);
        check(g.contains("A ruler every 100 px"), "with a ruler: " + g);
        Object left = Chromium.call(b -> WebSession.sessions.get(s).page.evaluate("() => !!document.getElementById('mk8-overlay')"));
        check(Boolean.FALSE.equals(left), "the drawing is removed after");
    }

    static void point() throws Exception {
        String p = session("op", "open", "url", SHOP + "/loja");
        String s = id(p);
        String after = session("op", "click", "session", s, "x", 700, "y", 220);
        check(after.contains("No carrinho"), "the named element at the point clicked: " + after);
        String typed = session("op", "type", "session", s, "x", 150, "y", 555, "text", "5555");
        check(typed.contains("\"Cartão\" = \"5555\""), "a point inside the iframe reaches its field: " + typed);
        check(fails(() -> session("op", "click", "session", s, "x", 130, "y", 610)).contains("cannot be undone"), "a ⛔ button by a point: refused as well");
        check(fails(() -> session("op", "click", "session", s, "x", 920, "y", 220)).contains("prepare it"), "an element with no name at the point: prepare only");
        check(fails(() -> session("op", "type", "session", s, "x", 5000, "y", 5000, "text", "x")).contains("nothing at"), "off the page");
    }

    static void canvas() throws Exception {
        String p = session("op", "open", "url", SHOP + "/loja");
        String s = id(p);
        String why = fails(() -> session("op", "click", "session", s, "x", 700, "y", 440));
        check(why.contains("nothing says what a click does") && why.contains("prepare"), "a canvas is never clicked: " + why);
        String ready = session("op", "prepare", "session", s, "x", 700, "y", 440, "summary", "Clicar no botão verde do desenho");
        check(ready.startsWith("READY — NOT DONE"), "prepared: " + ready);
        String token = ready.replaceFirst("(?s).*\"token\":\"([0-9a-f]+)\".*", "$1");
        String done = Chromium.call(b -> WebSession.commit(KernelEvent.MAPPER.createObjectNode().put("session", s).put("token", token), shown::add));
        check(done.contains("canvas clicado"), "done after the owner's yes: " + done);
        Chromium.call(b -> WebRoutine.routine(b, KernelEvent.MAPPER.createObjectNode().put("op", "save").put("session", s).put("name", "desenho"), root, "conv-1", shown::add));
        JsonNode st = KernelEvent.MAPPER.readTree(data.resolve("routines/desenho.json").toFile()).path("steps").get(1);
        check(st.path("do").asText().equals("commit") && st.path("target").path("x").asInt() == 700 && st.path("target").path("y").asInt() == 440,
                "the routine keeps the point of what has no name: " + st);
        String replay = Chromium.call(b -> WebRoutine.replay(b, KernelEvent.MAPPER.createObjectNode().put("name", "desenho"), root, "conv-1", shown::add));
        check(replay.contains("canvas clicado"), "replayed at the point: " + replay);
    }

    static void code() throws Exception {
        String p = session("op", "open", "url", SHOP + "/codigo");
        String s = id(p);
        asked.clear();
        new Thread(() -> { try { Thread.sleep(2_000); vault.put("WEB_LOGIN_SHOP_EXAMPLE_COM_CODE", "123456"); } catch (InterruptedException ignored) {} }).start();
        String r = login("op", "code", "session", s, "ref", ref(p, "\"Código\""));
        check(asked.size() == 1 && asked.get(0).startsWith("WEB_LOGIN_SHOP_EXAMPLE_COM_CODE | ") && asked.get(0).contains("shop.example.com"), "asked: " + asked);
        check(r.startsWith("typed the code") && !r.contains("123456") && r.contains("Page: Conta"), "typed, never shown, sent: " + r);
        check(!vault.containsKey("WEB_LOGIN_SHOP_EXAMPLE_COM_CODE"), "deleted from the vault");
        check(Files.isRegularFile(WebSession.loginFile("shop.example.com")), "the sign-in kept");
    }

    static void waiting() throws Exception {
        int wait = WebSession.codeWaitSeconds;
        WebSession.codeWaitSeconds = 2;
        try {
            String p = session("op", "open", "url", SHOP + "/codigo");
            String s = id(p), k = ref(p, "\"Código\"");
            asked.clear();
            vault.put("WEB_LOGIN_SHOP_EXAMPLE_COM_CODE", "000000");                // an old one, from before
            String w = login("op", "code", "session", s, "ref", k, "submit", false);
            check(w.startsWith("WAITING") && w.contains("again: true") && asked.size() == 1, "waiting, asked once: " + w);
            check(!vault.containsKey("WEB_LOGIN_SHOP_EXAMPLE_COM_CODE"), "the old code thrown away, never typed");
            vault.put("WEB_LOGIN_SHOP_EXAMPLE_COM_CODE", "654321");
            String t = login("op", "code", "session", s, "ref", k, "submit", false, "again", true);
            check(asked.size() == 1, "no new ask");
            check(t.contains("\"Código\" = \"654321\""), "the new one typed: " + t);
            check(fails(() -> login("op", "code", "session", s, "ref", ref(t, "Confirmar"))).contains("is not a field"), "only into a field");
        } finally { WebSession.codeWaitSeconds = wait; }
    }

    static void manifest() throws Exception {
        JsonNode m = KernelEvent.MAPPER.readTree(MANIFEST.toFile());
        check(m.path("version").asText().startsWith("2.2."), "2.2.x");
        Map<String, JsonNode> caps = new HashMap<>();
        m.path("capabilities").forEach(c -> caps.put(c.path("name").asText(), c));
        JsonNode sp = caps.get("tool.browser.session").path("inputSchema").path("properties");
        for (String f : List.of("marks", "grid", "x", "y")) check(sp.has(f), "session takes " + f);
        JsonNode login = caps.get("tool.browser.login");
        check(login.path("inputSchema").path("properties").path("op").toString().contains("code") && login.path("guarded").asBoolean(), "login op:code, guarded");
        JsonNode web = m.path("config").path("web");
        check(web.path("codeWaitSeconds").asInt() > 0 && web.path("codeWaitSeconds").asInt() < 90, "waits less than a tool call lasts");
        check(!web.path("messages").path("codePrompt").asText("").isBlank(), "the code's prompt is configured");
    }
}
