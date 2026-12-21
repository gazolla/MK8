///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/t-kiwi/tools/tool-browser/BrowserTool.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;

/**
 * BrowserRoutineTests — tool-browser 2.1: web routines (WebRoutine.java) and page watchers
 * (WebWatch.java), on pages served from memory (WebSession.fixture: no network). A session's steps
 * kept as a routine, tried (stopping before the step that cannot be undone) and replayed with new
 * values; a page that changed breaks it at that step (the owner told) and op:fix makes a new
 * version; a routine recorded while someone uses the window (driven here, headless), a password
 * never kept; watchers that tell when a page changes or a condition becomes true, once.
 * Needs a browser (Edge, Chrome or MK8_BROWSER), as tool-browser does.
 *
 *   jbang tests/BrowserRoutineTests.java      (from the MK8 root, after tests/Setup.java)
 */
public class BrowserRoutineTests {

    static int passed = 0, failed = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body body) {
        try { body.run(); System.out.println("  PASS  " + name); passed++; }
        catch (Throwable t) { System.out.println("  FAIL  " + name + " -> " + t); t.printStackTrace(System.out); failed++; }
        finally { closeAll(); }
    }
    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }

    static final Path MANIFEST = Path.of("projects/t-kiwi/tools/tool-browser/plugin.json").toAbsolutePath();
    static final String SHOP = "https://shop.example.com", PRICES = "https://precos.example.net";
    static Path root, data;
    static final List<Path> shown = new ArrayList<>();
    static final List<String> notes = Collections.synchronizedList(new ArrayList<>());
    static final Map<String, String> vault = new HashMap<>();
    static final Map<String, String> pages = new HashMap<>();

    static String form(String nameLabel) {
        return """
            <html><head><title>Pedido</title></head><body>
            <h1>Seu pedido</h1>
            <form action="/done" method="post">
              <label for="n">%s</label><input id="n" name="nome">
              <label for="c">Cor</label><select id="c" name="cor"><option value="r">Vermelho</option><option value="a">Azul</option></select>
              <button>Enviar pedido</button>
            </form>
            <button type="button" onclick="this.innerText='Mostrando tudo'">Mostrar mais</button>
            </body></html>""".formatted(nameLabel);
    }

    public static void main(String[] args) throws Exception {
        root = Files.createTempDirectory("browser-routine-ws");
        data = Files.createTempDirectory("browser-routine-data");
        WebSession.dataDir = data;
        JsonNode web = KernelEvent.MAPPER.readTree(MANIFEST.toFile()).path("config").path("web");
        WebSession.configure(web);
        WebRoutine.configure(web);
        WebWatch.configure(web);
        WebSession.secrets = (key, session) -> vault.get(key);
        WebRoutine.notifier = notes::add;
        pages.put(SHOP + "/pedido", form("Nome"));
        pages.put(SHOP + "/done", "<html><title>Obrigado</title><body><p>Pedido recebido</p></body></html>");
        pages.put(SHOP + "/entrar", """
                <html><title>Entrar</title><body><form action="/conta" method="post">
                <label for="u">E-mail</label><input id="u" name="u"><label for="p">Senha</label><input id="p" type="password" name="p">
                <button>Entrar</button></form></body></html>""");
        pages.put(SHOP + "/conta", "<html><title>Conta</title><body><p>Olá, Ana</p></body></html>");
        pages.put(PRICES + "/tv", "<html><title>TV</title><body><h1>TV 50</h1><p>Preço: R$ 350,00</p><p>Atualizado às 10:00</p></body></html>");
        WebSession.fixture = pages;
        WebSession.sitesChange(KernelEvent.MAPPER.createObjectNode().put("op", "add").put("host", "shop.example.com"));
        try {
            test("save: a session's steps become a routine, the step that cannot be undone marked", BrowserRoutineTests::save);
            test("try: new values by field name; stops before the step that cannot be undone", BrowserRoutineTests::tryIt);
            test("replay: every step, the commit recorded; an unknown field refused", BrowserRoutineTests::replay);
            test("broken: the replay stops at that step and tells the owner; fix makes v2, v1 kept", BrowserRoutineTests::brokenAndFixed);
            test("the step that cannot be undone only on the page it was kept on", BrowserRoutineTests::commitPage);
            test("record: what is done in the window becomes the routine", BrowserRoutineTests::record);
            test("record: a password is never kept; the sign-in types the vault's", BrowserRoutineTests::recordLogin);
            test("watch changed: the baseline, then told once per change", BrowserRoutineTests::watchChanged);
            test("watch below: told when it becomes true, once; near not found refused", BrowserRoutineTests::watchBelow);
            test("numbers: 1.299,90 · 1,299.90 · 1,5 · 12.000", BrowserRoutineTests::numbers);
            test("due: a watch is read when its time comes", BrowserRoutineTests::due);
            test("manifest: replay only from a workflow; watch for the assistant; persistent; texts", BrowserRoutineTests::manifest);
        } finally {
            Chromium.close();
        }
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    static String session(Object... kv) throws Exception {
        ObjectNode in = KernelEvent.MAPPER.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) in.put((String) kv[i], String.valueOf(kv[i + 1]));
        return Chromium.call(b -> WebSession.session(b, in, root, shown::add));
    }

    static String routine(ObjectNode in) throws Exception {
        return Chromium.call(b -> WebRoutine.routine(b, in, root, "conv-1", shown::add));
    }

    static String replay(ObjectNode in) throws Exception {
        return Chromium.call(b -> WebRoutine.replay(b, in, root, "conv-1", shown::add));
    }

    static String watch(ObjectNode in) throws Exception { return Chromium.call(b -> WebWatch.watch(b, in)); }

    static ObjectNode in(Object... kv) {
        ObjectNode o = KernelEvent.MAPPER.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] instanceof JsonNode j) o.set((String) kv[i], j);
            else if (kv[i + 1] instanceof Integer n) o.put((String) kv[i], n);
            else o.put((String) kv[i], String.valueOf(kv[i + 1]));
        }
        return o;
    }

    static String fails(Body b) {
        try { b.run(); } catch (Exception e) { return String.valueOf(e.getMessage()); }
        throw new AssertionError("expected a refusal");
    }

    static String id(String page) { return page.lines().filter(l -> l.startsWith("Session: ")).findFirst().orElseThrow().substring(9).strip(); }

    static String ref(String page, String text) {
        return page.lines().filter(l -> l.matches("e\\d+ · .*") && l.contains(text)).findFirst()
                .orElseThrow(() -> new AssertionError("no element with " + text + " in\n" + page)).split(" ")[0];
    }

    static void closeAll() { for (var s : List.copyOf(WebSession.sessions.values())) WebSession.close(s); }

    static int commits() throws Exception {
        Path f = data.resolve("commits.jsonl");
        return Files.isRegularFile(f) ? Files.readAllLines(f).size() : 0;
    }

    /** The order form done by hand in a session, the commit included, kept as "pedido". */
    static void keepOrder() throws Exception {
        pages.put(SHOP + "/pedido", form("Nome"));
        try (var old = Files.newDirectoryStream(data.resolve("routines"), "pedido*.json")) { for (Path f : old) Files.delete(f); }
        catch (NoSuchFileException none) {}
        String p = session("op", "open", "url", SHOP + "/pedido");
        String s = id(p);
        session("op", "type", "session", s, "ref", ref(p, "\"Nome\""), "text", "Ana");
        session("op", "click", "session", s, "ref", ref(p, "Mostrar mais"));
        String p2 = session("op", "select", "session", s, "ref", ref(p, "\"Cor\""), "value", "Azul");
        String ready = session("op", "prepare", "session", s, "ref", ref(p2, "Enviar pedido"), "summary", "Enviar o pedido");
        String token = ready.replaceFirst("(?s).*\"token\":\"([0-9a-f]+)\".*", "$1");
        Chromium.call(b -> WebSession.commit(in("session", s, "token", token), shown::add));
        routine(in("op", "save", "session", s, "name", "pedido"));
    }

    // ── routines ───────────────────────────────────────────────────────────────

    static void save() throws Exception {
        keepOrder();
        String show = routine(in("op", "show", "name", "pedido"));
        check(show.contains("1. open " + SHOP + "/pedido") && show.contains("type \"Ana\" in \"Nome\"") && show.contains("click \"Mostrar mais\"")
                && show.contains("choose \"Azul\" in \"Cor\""), "the steps: " + show);
        check(show.contains("⛔ click \"Enviar pedido\" — cannot be undone: Enviar o pedido"), "the commit marked: " + show);
        check(show.contains("Fields that params may change: Nome, Cor"), "the fields: " + show);
        check(show.contains("tool.browser.replay does every step, the ⛔ one too: it SENDS"), "says the replay sends: " + show);
        check(routine(in("op", "list")).contains("pedido"), "listed");
        check(fails(() -> routine(in("op", "save", "session", "s999", "name", "x"))).contains("no open session"), "a session is needed");
        // saved at READY (before the owner's yes): the prepared step ends the routine
        String p = session("op", "open", "url", SHOP + "/pedido");
        String sid = id(p);
        session("op", "type", "session", sid, "ref", ref(p, "\"Nome\""), "text", "Rui");
        session("op", "prepare", "session", sid, "ref", ref(p, "Enviar pedido"), "summary", "Enviar o pedido de Rui");
        String ready = routine(in("op", "save", "session", sid, "name", "pronto"));
        check(ready.contains("3. ⛔ click \"Enviar pedido\" — cannot be undone: Enviar o pedido de Rui"), "the prepared step kept: " + ready);
        check(fails(() -> routine(in("op", "show", "name", "Bad Name"))).contains("lowercase"), "names checked");
    }

    static void tryIt() throws Exception {
        keepOrder();
        int before = commits();
        String r = routine(in("op", "try", "name", "pedido", "params", KernelEvent.MAPPER.createObjectNode().put("nome", "Bia")));
        check(r.startsWith("STOPPED before step 5") && r.contains("Only tool.browser.replay"), "stopped before the commit: " + r);
        check(r.contains("\"Nome\" = \"Bia\""), "the new value typed (field by name, case aside): " + r);
        check(commits() == before, "nothing sent");
        check(!WebSession.sessions.isEmpty(), "the session stays open for a look");
    }

    static void replay() throws Exception {
        keepOrder();
        int before = commits(), open = WebSession.sessions.size();
        String r = replay(in("name", "pedido", "params", KernelEvent.MAPPER.createObjectNode().put("Nome", "Caio")));
        check(r.startsWith("DONE: routine pedido") && r.contains("Pedido recebido"), "done: " + r);
        check(commits() == before + 1, "the commit recorded");
        JsonNode rec = KernelEvent.MAPPER.readTree(Files.readAllLines(data.resolve("commits.jsonl")).getLast());
        check(rec.path("token").asText().startsWith("routine pedido v"), "recorded as the routine's: " + rec);
        check(rec.path("summary").asText().contains("com os valores") && rec.path("summary").asText().contains("Caio"), "the values it ran with: " + rec);
        check(WebSession.sessions.size() == open, "the replay closes its session");
        check(fails(() -> replay(in("name", "pedido", "params", KernelEvent.MAPPER.createObjectNode().put("Cidade", "X")))).contains("no field 'cidade'"),
                "an unknown field refused before anything is done");
    }

    static void brokenAndFixed() throws Exception {
        keepOrder();
        pages.put(SHOP + "/pedido", form("Seu nome"));                         // the site renamed the field
        notes.clear();
        int before = commits();
        String why = fails(() -> replay(in("name", "pedido")));
        check(why.contains("broke at step 2") && why.contains("no field \"Nome\""), "stops at step 2: " + why);
        check(notes.size() == 1 && notes.get(0).contains("\"pedido\" parou no passo 2"), "the owner told: " + notes);
        check(commits() == before, "nothing sent");
        String t = routine(in("op", "try", "name", "pedido"));
        check(t.startsWith("BROKEN at step 2") && t.contains("op:fix"), "try shows where: " + t);
        String s = id(t.substring(t.indexOf("Session: ")));
        check(fails(() -> routine(in("op", "fix", "name", "pedido", "step", 2, "session", s, "ref", ref(t, "Mostrar mais")))).contains("needs a field"),
                "a fix with another kind of element refused");
        String fixed = routine(in("op", "fix", "name", "pedido", "step", 2, "session", s, "ref", ref(t, "Seu nome")));
        check(fixed.contains("fixed step 2 (v2; v1 kept)") && fixed.contains("in \"Seu nome\""), "v2: " + fixed);
        check(Files.isRegularFile(data.resolve("routines/pedido.v1.json")), "v1 kept beside it");
        String again = routine(in("op", "try", "name", "pedido"));
        check(again.startsWith("STOPPED before step 5"), "works again: " + again);
        pages.put(SHOP + "/pedido", form("Nome"));
    }

    static void commitPage() throws Exception {
        keepOrder();
        Path f = data.resolve("routines/pedido.json");
        ObjectNode r = (ObjectNode) KernelEvent.MAPPER.readTree(f.toFile());
        ((ObjectNode) r.path("steps").get(4)).put("url", SHOP + "/outro");
        Files.writeString(f, r.toPrettyString());
        int before = commits();
        String why = fails(() -> replay(in("name", "pedido")));
        check(why.contains("broke at step 5") && why.contains("was kept on " + SHOP + "/outro"), "another page refused: " + why);
        check(commits() == before, "nothing sent");
    }

    static void awaitRecording(String name) throws Exception {
        long until = System.currentTimeMillis() + 90_000;
        while ((WebSession.windowOpen != null || !Files.isRegularFile(data.resolve("routines/" + name + ".json"))) && System.currentTimeMillis() < until) Thread.sleep(200);
        check(Files.isRegularFile(data.resolve("routines/" + name + ".json")), "kept after the window closed; notes: " + notes);
    }

    static void record() throws Exception {
        notes.clear();
        check(fails(() -> WebRoutine.record(PRICES + "/tv", "tv")).contains("only on an allowed site"), "only on an allowed site");
        WebRoutine.recordDriver = p -> {
            p.fill("#n", "Duda");
            p.selectOption("#c", "a");
            p.click("text=Mostrar mais");
            p.click("text=Enviar pedido");
            p.waitForURL("**/done");
            p.close();
        };
        try {
            String r = WebRoutine.record(SHOP + "/pedido", "gravada");
            check(r.contains("window opened") && r.contains("'gravada'"), "answers at once: " + r);
            awaitRecording("gravada");
        } finally { WebRoutine.recordDriver = null; }
        String show = routine(in("op", "show", "name", "gravada"));
        check(show.contains("type \"Duda\" in \"Nome\"") && show.contains("choose \"a\" in \"Cor\"") && show.contains("click \"Mostrar mais\"")
                && show.contains("⛔ click \"Enviar pedido\""), "the owner's steps: " + show);
        check(show.contains("recorded"), "its source");
        check(notes.stream().anyMatch(n -> n.contains("\"gravada\" gravada")), "the owner told: " + notes);
        String t = routine(in("op", "try", "name", "gravada", "params", KernelEvent.MAPPER.createObjectNode().put("Nome", "Eva")));
        check(t.startsWith("STOPPED before step 5") && t.contains("\"Nome\" = \"Eva\""), "a recorded routine runs: " + t);
    }

    static void recordLogin() throws Exception {
        WebRoutine.recordDriver = p -> {
            p.fill("#u", "ana@example.com");
            p.fill("#p", "segredo-123");
            p.click("text=Entrar");
            p.waitForURL("**/conta");
            p.close();
        };
        try {
            WebRoutine.record(SHOP + "/entrar", "entrar");
            awaitRecording("entrar");
        } finally { WebRoutine.recordDriver = null; }
        String kept = Files.readString(data.resolve("routines/entrar.json"));
        check(!kept.contains("segredo-123"), "the password is never kept");
        String show = routine(in("op", "show", "name", "entrar"));
        check(show.contains("type \"ana@example.com\" in \"E-mail\"") && show.contains("the vault's password in \"Senha\" + Enter") && !show.contains("⛔"),
                "the sign-in's button became Enter in the password field: " + show);
        check(fails(() -> replay(in("name", "entrar"))).contains("no password for shop.example.com"), "no password in the vault: says which key");
        vault.put("WEB_LOGIN_SHOP_EXAMPLE_COM_PASS", "segredo-123");
        String r = replay(in("name", "entrar"));
        check(r.contains("Page: Conta"), "signed in with the vault's: " + r);
        check(Files.isRegularFile(WebSession.loginFile("shop.example.com")), "the sign-in kept for the site");
    }

    // ── watchers ───────────────────────────────────────────────────────────────

    static String tv(String price, String time) {
        return "<html><title>TV</title><body><h1>TV 50</h1><p>Preço: R$ " + price + "</p><p>Atualizado às " + time + "</p></body></html>";
    }

    static void watchChanged() throws Exception {
        pages.put(PRICES + "/tv", tv("350,00", "10:00"));
        notes.clear();
        String a = watch(in("op", "add", "url", PRICES + "/tv", "label", "Preço da TV", "near", "Preço"));
        check(a.startsWith("watching w") && a.contains("Now: \"Preço: R$ 350,00 Atualizado às 10:00\""), "the baseline, what it reads now: " + a);
        String id = a.substring(9, a.indexOf(' ', 9));
        check(notes.isEmpty(), "the first read tells nothing");
        check(watch(in("op", "check", "id", id)).startsWith("unchanged"), "unchanged");
        pages.put(PRICES + "/tv", tv("349,00", "10:00"));
        String c = watch(in("op", "check", "id", id));
        check(c.startsWith("CHANGED") && notes.size() == 1 && notes.get(0).contains("Preço da TV mudou") && notes.get(0).contains("R$ 349,00"), "told: " + notes);
        check(watch(in("op", "check", "id", id)).startsWith("unchanged") && notes.size() == 1, "once per change");
        check(watch(in("op", "list")).contains(id), "listed");
        check(watch(in("op", "remove", "id", id)).startsWith("removed") && watch(in("op", "list")).equals("No page watched."), "removed");
    }

    static void watchBelow() throws Exception {
        pages.put(PRICES + "/tv", tv("350,00", "10:00"));
        notes.clear();
        check(fails(() -> watch(in("op", "add", "url", PRICES + "/tv", "near", "Desconto", "when", "below", "value", "300"))).contains("\"Desconto\" is not on the page"),
                "near not found: nothing kept");
        check(fails(() -> watch(in("op", "add", "url", PRICES + "/tv", "near", "Preço", "when", "below"))).contains("needs a value"), "a value");
        String a = watch(in("op", "add", "url", PRICES + "/tv", "label", "TV", "near", "Preço", "when", "below", "value", "300", "everyMinutes", 1));
        String id = a.substring(9, a.indexOf(' ', 9));
        check(a.contains("every " + WebWatch.minMinutes + " min"), "at least the minimum interval: " + a);
        check(watch(in("op", "check", "id", id)).startsWith("not met"), "350 is not below 300");
        pages.put(PRICES + "/tv", tv("1.299,90", "11:00"));
        check(watch(in("op", "check", "id", id)).startsWith("not met"), "1.299,90 is not below 300");
        pages.put(PRICES + "/tv", tv("299,90", "12:00"));
        String m = watch(in("op", "check", "id", id));
        check(m.startsWith("MET") && notes.size() == 1 && notes.get(0).contains("abaixo de 300"), "told when it becomes true: " + m + " " + notes);
        pages.put(PRICES + "/tv", tv("289,90", "13:00"));
        check(watch(in("op", "check", "id", id)).startsWith("still met") && notes.size() == 1, "once while it stays true");
        watch(in("op", "remove", "id", id));
    }

    static void numbers() {
        check(WebWatch.number("R$ 1.299,90") == 1299.9, "pt-BR");
        check(WebWatch.number("$1,299.90") == 1299.9, "en");
        check(WebWatch.number("1,5 kg") == 1.5, "a decimal comma");
        check(WebWatch.number("12.000 pessoas") == 12000, "thousands");
        check(WebWatch.number("299.9") == 299.9, "a decimal point");
        check(WebWatch.number("sem número") == null, "none");
    }

    static void due() throws Exception {
        pages.put(PRICES + "/tv", tv("350,00", "10:00"));
        notes.clear();
        String a = watch(in("op", "add", "url", PRICES + "/tv", "label", "TV", "near", "Preço"));
        String id = a.substring(9, a.indexOf(' ', 9));
        check(!WebWatch.anyDue(), "just read: not due");
        Path f = data.resolve("watches.json");
        ObjectNode all = (ObjectNode) KernelEvent.MAPPER.readTree(f.toFile());
        ((ObjectNode) all.path("watches").get(0)).put("checked", 0);
        Files.writeString(f, all.toPrettyString());
        pages.put(PRICES + "/tv", tv("340,00", "10:00"));
        check(WebWatch.anyDue(), "its time came");
        Chromium.call(b -> { WebWatch.due(b); return null; });
        check(notes.size() == 1 && notes.get(0).contains("340,00"), "read and told: " + notes);
        check(!WebWatch.anyDue() && WebWatch.all().get(0).path("last").asText().contains("340,00"), "kept");
        watch(in("op", "remove", "id", id));
    }

    static void manifest() throws Exception {
        JsonNode m = KernelEvent.MAPPER.readTree(MANIFEST.toFile());
        check(m.path("version").asText().startsWith("2.1."), "2.1.x");
        check(m.path("lifecycle").path("mode").asText().equals("persistent"), "persistent: the watches need it");
        Map<String, JsonNode> caps = new HashMap<>();
        m.path("capabilities").forEach(c -> caps.put(c.path("name").asText(), c));
        JsonNode replay = caps.get("tool.browser.replay");
        check(replay.path("guarded").asBoolean() && replay.path("allowedCallerTypes").toString().equals("[\"system\"]")
                && replay.path("tags").toString().equals("[\"web-commit\"]"), "replay: from a workflow only, no agent sees it");
        JsonNode routine = caps.get("tool.browser.routine");
        check(routine.path("internal").asBoolean() && routine.path("tags").toString().equals("[\"web-act\"]"), "routine: the operator's");
        JsonNode watch = caps.get("tool.browser.watch");
        check(!watch.path("internal").asBoolean() && watch.path("tags").toString().equals("[\"browser-watch\"]"), "watch: the assistant's");
        check(m.path("publishes").toString().contains("owner.notify"), "tells the owner");
        for (String sub : List.of("routine", "replay", "watch"))
            check(m.path("subscribes").toString().contains("capability.tool.browser." + sub), "subscribes " + sub);
        JsonNode msgs = m.path("config").path("web").path("messages");
        for (String k : List.of("routineRecorded", "routineEmpty", "routineBroken", "recordedStep", "watchChanged", "watchMet", "watchFailing",
                "rule-contains", "rule-below", "rule-above", "routineValues"))
            check(!msgs.path(k).asText("").isBlank(), "message " + k);
    }
}
