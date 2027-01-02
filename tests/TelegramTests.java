///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//DEPS com.github.pengrad:java-telegram-bot-api:8.3.0
//SOURCES ../projects/t-kiwi/system/telegram/TelegramPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/**
 * Tests for Telegram rich formatting (TelegramRichText) and TelegramPlugin Bot API 8.3 helpers.
 *
 * Run: jbang tests/TelegramTests.java
 */
public class TelegramTests {

    static int passed = 0, failed = 0;

    interface TestBody { void run() throws Exception; }

    static void test(String name, TestBody body) {
        try {
            body.run();
            System.out.println("  PASS  " + name);
            passed++;
        } catch (Throwable t) {
            System.out.println("  FAIL  " + name + " -> " + t);
            failed++;
        }
    }

    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        test("inline styles: bold, italic, bold+italic, underline, strike, spoiler & snake_case safe",
                TelegramTests::inlineStyles);
        test("headings, bullets, horizontal rules & HTML escaping",
                TelegramTests::blocksAndEscaping);
        test("code blocks with language and inline code keep HTML escaped",
                TelegramTests::codeBlocks);
        test("blockquotes become <blockquote expandable> when long",
                TelegramTests::blockquotes);
        test("markdown tables render aligned inside <pre>",
                TelegramTests::tables);
        test("links allow http/https/tg and reject javascript:/data:",
                TelegramTests::links);
        test("custom animated emojis: <tg-emoji>, markdown syntax & customEmojis map",
                TelegramTests::customEmojis);
        test("splitHtml keeps open tags balanced across chunks",
                TelegramTests::splitHtmlBalanced);
        test("TelegramPlugin effects resolution, thinking HTML & plugin.json schema",
                TelegramTests::pluginHelpersAndManifest);
        test("updates of one chat handled in order, chats in parallel (concorrencia C3)",
                TelegramTests::updatesInOrderPerChat);
        test("transient poll errors escalate to ERROR only after 3 consecutive failures",
                TelegramTests::transientPollEscalation);
        test("onboarding: a stranger hears one line; the deep link pairs; welcomed; owner told",
                TelegramTests::pairingFlow);
        test("onboarding: setup without a token guides; with one, a one-tap link; unpair",
                TelegramTests::setupCapability);
        test("onboarding: a refused token is detected; the manifest declares setup and the secret",
                TelegramTests::refusedTokenAndManifest);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Onboarding against a fake Telegram (local HTTP server speaking the Bot API) ──

    record Call(String method, String token, String body) {}

    static final class FakeTelegram implements AutoCloseable {
        final com.sun.net.httpserver.HttpServer server;
        final List<Call> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicInteger nextId = new java.util.concurrent.atomic.AtomicInteger(100);

        FakeTelegram() throws java.io.IOException {
            server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", ex -> {
                String path = ex.getRequestURI().getPath();                 // /bot<token>/<method>
                String tok = path.substring(4, path.lastIndexOf('/'));
                String method = path.substring(path.lastIndexOf('/') + 1);
                String body = java.net.URLDecoder.decode(new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                        java.nio.charset.StandardCharsets.UTF_8);
                calls.add(new Call(method, tok, body));
                String reply;
                int status = 200;
                if (tok.equals("BAD")) { status = 401; reply = "{\"ok\":false,\"error_code\":401,\"description\":\"Unauthorized\"}"; }
                else reply = switch (method) {
                    case "getMe" -> "{\"ok\":true,\"result\":{\"id\":1,\"is_bot\":true,\"first_name\":\"Kiwi\",\"username\":\"KiwiTestBot\"}}";
                    case "sendMessage", "editMessageText" -> "{\"ok\":true,\"result\":{\"message_id\":" + nextId.incrementAndGet()
                            + ",\"date\":0,\"chat\":{\"id\":7,\"type\":\"private\"},\"text\":\"x\"}}";
                    default -> "{\"ok\":true,\"result\":true}";
                };
                byte[] b = reply.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(status, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            server.start();
        }

        String api() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/bot"; }

        List<Call> named(String method) { return calls.stream().filter(c -> c.method().equals(method)).toList(); }

        public void close() { server.stop(0); }
    }

    static java.io.ByteArrayOutputStream bus;

    static void setUp(FakeTelegram fake) throws Exception {
        TelegramPlugin.statePath = java.nio.file.Files.createTempDirectory("tgstate").resolve("telegram.json");
        TelegramPlugin.st.paired.clear();
        TelegramPlugin.st.toldMissingToken = false;
        TelegramPlugin.toldStranger.clear();
        TelegramPlugin.apiUrl = fake.api();
        TelegramPlugin.bot = TelegramPlugin.newBot("T");
        TelegramPlugin.token = "T";
        TelegramPlugin.botUsername = "KiwiTestBot";
        TelegramPlugin.state = "connected";
        var config = (com.fasterxml.jackson.databind.node.ObjectNode) KernelEvent.MAPPER.readTree(java.nio.file.Path.of("projects/t-kiwi/system/telegram/plugin.json").toFile()).path("config");
        TelegramPlugin.configure(config.put("language", "pt"));
        bus = new java.io.ByteArrayOutputStream();
        TelegramPlugin.globalOut = bus;
        TelegramPlugin.channel = TelegramPlugin.newChannel();
    }

    static com.pengrad.telegrambot.model.Update update(long user, String text) {
        return com.pengrad.telegrambot.utility.BotUtils.parseUpdate("{\"update_id\":1,\"message\":{\"message_id\":5,\"date\":0,"
                + "\"chat\":{\"id\":" + user + ",\"type\":\"private\"},\"from\":{\"id\":" + user + ",\"is_bot\":false,"
                + "\"first_name\":\"Ana\",\"username\":\"ana\"},\"text\":" + KernelEvent.MAPPER.valueToTree(text) + "}}");
    }

    static String busText() { return bus.toString(java.nio.charset.StandardCharsets.UTF_8); }

    static void pairingFlow() throws Exception {
        try (FakeTelegram fake = new FakeTelegram()) {
            setUp(fake);
            TelegramPlugin.handleUpdate(update(7, "oi"));
            TelegramPlugin.handleUpdate(update(7, "oi de novo"));
            check(fake.named("sendMessage").size() == 1 && fake.named("sendMessage").get(0).body().contains("/pair"), "one polite line: " + fake.calls);
            check(!busText().contains("chat.prompt"), "a stranger reaches nobody");
            TelegramPlugin.handleUpdate(update(7, "/start 000000"));
            check(fake.named("sendMessage").get(1).body().contains("inválido"), "a wrong code is refused");
            String code = TelegramPlugin.ensureCode(true);
            TelegramPlugin.handleUpdate(update(7, "/start " + code));                    // the deep link t.me/<bot>?start=<code>
            check(TelegramPlugin.st.paired.contains("7") && TelegramPlugin.channel.allowed("7"), "paired");
            check(busText().contains("chat.prompt") || fake.named("editMessageText").size() == 2, "welcomed, by the assistant (or, before telegram 1.3.9, by a card): " + fake.calls);
            check(java.nio.file.Files.readString(TelegramPlugin.statePath).contains("\"7\""), "saved");
            check(busText().contains("owner.notify") && busText().contains("@ana"), "the owner is told");
            TelegramPlugin.handleUpdate(update(7, "/start " + code));
            check(TelegramPlugin.st.paired.size() == 1, "a used code does not pair again");
        }
    }

    static void setupCapability() throws Exception {
        try (FakeTelegram fake = new FakeTelegram()) {
            setUp(fake);
            @SuppressWarnings("unchecked")
            var r = (Map<String, Object>) TelegramPlugin.capSetup(KernelEvent.MAPPER.readTree("{}"));
            check(r.get("pairingLink").toString().matches("https://t\\.me/KiwiTestBot\\?start=\\d{6}") && r.get("bot").equals("@KiwiTestBot"), "link: " + r);
            check(r.get("nextStep").toString().contains("t.me/KiwiTestBot"), "next step: " + r.get("nextStep"));
            TelegramPlugin.st.paired.add("9");
            @SuppressWarnings("unchecked")
            var ready = (Map<String, Object>) TelegramPlugin.capSetup(KernelEvent.MAPPER.readTree("{}"));
            check(!ready.containsKey("pairingLink") && ready.get("nextStep").toString().contains("ready"), "ready: " + ready);
            TelegramPlugin.capSetup(KernelEvent.MAPPER.readTree("{\"action\":\"unpair\",\"userId\":\"9\"}"));
            check(TelegramPlugin.st.paired.isEmpty() && !TelegramPlugin.channel.allowed("9"), "unpaired");
            TelegramPlugin.bot = null;
            TelegramPlugin.state = "waiting-token";
            if (TelegramPlugin.currentToken() == null) {                     // no token here, no kernel: the guide
                try { TelegramPlugin.capSetup(KernelEvent.MAPPER.readTree("{}")); check(false, "should fail"); }
                catch (IllegalStateException e) { check(e.getMessage().contains("TELEGRAM_BOT_TOKEN is not set") && e.getMessage().contains("BotFather"), e.getMessage()); }
            }
        }
    }

    static void refusedTokenAndManifest() throws Exception {
        try (FakeTelegram fake = new FakeTelegram()) {
            setUp(fake);
            TelegramPlugin.bot = TelegramPlugin.newBot("BAD");
            check(!TelegramPlugin.tokenAccepted(), "401 refused");
            TelegramPlugin.bot = TelegramPlugin.newBot("T");
            check(TelegramPlugin.tokenAccepted() && "KiwiTestBot".equals(TelegramPlugin.botUsername), "accepted");
        }
        check("123456".equals(Pairing.codeIn("/start 123456")) && "123456".equals(Pairing.codeIn("/pair@KiwiTestBot 123456")), "commands");
        JsonNode pj = KernelEvent.MAPPER.readTree(java.nio.file.Path.of("projects/t-kiwi/system/telegram/plugin.json").toFile());
        check(pj.path("capabilities").findValuesAsText("name").contains("system.telegram.setup"), "setup capability");
        check(pj.path("secrets").get(0).path("key").asText().equals("TELEGRAM_BOT_TOKEN") && !pj.path("secrets").get(0).has("value"), "secret declared, no value");
        check(pj.path("subscribes").toString().contains("capability.system.telegram.setup"), "subscribed");
    }

    static void transientPollEscalation() {
        check(!TelegramPlugin.shouldAlertPollError(1, "502", null), "1st transient poll error stays warning");
        check(!TelegramPlugin.shouldAlertPollError(2, "timeout", "502"), "2nd consecutive error (even different) waits");
        check(TelegramPlugin.shouldAlertPollError(3, "timeout", "timeout"), "3rd consecutive error alerts Triage");
        check(!TelegramPlugin.shouldAlertPollError(4, "timeout", "timeout"), "same ongoing error does not spam every 3s");
        check(TelegramPlugin.shouldAlertPollError(4, "503", "timeout"), "new error after threshold alerts once");
    }

    static void updatesInOrderPerChat() throws Exception {
        var ex = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        var seen = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        int n = 150;
        for (int i = 0; i < n; i++) {
            int k = i;
            TelegramPlugin.inOrder(42L, () -> { try { Thread.sleep(k % 3); } catch (InterruptedException ignored) {} seen.add(k); }, ex);
        }
        var gate = new java.util.concurrent.CountDownLatch(1);
        var other = new java.util.concurrent.CountDownLatch(1);
        TelegramPlugin.inOrder(7L, () -> { try { gate.await(); } catch (InterruptedException ignored) {} }, ex);
        TelegramPlugin.inOrder(8L, other::countDown, ex);
        check(other.await(2, java.util.concurrent.TimeUnit.SECONDS), "another chat does not wait for a busy one");
        gate.countDown();
        long deadline = System.currentTimeMillis() + 20_000;
        while ((seen.size() < n || !TelegramPlugin.chatQueues.isEmpty()) && System.currentTimeMillis() < deadline) Thread.sleep(20);
        check(seen.equals(java.util.stream.IntStream.range(0, n).boxed().toList()), "one chat: in the order received");
        check(TelegramPlugin.chatQueues.isEmpty(), "idle chats leave no queue behind");
    }

    static void inlineStyles() {
        String html = TelegramRichText.toHtml(
                "Olá ***mundo***, **negrito**, __forte__, *italico*, _suave_, ++sublinhado++, ~~tachado~~, ||segredo|| e var TELEGRAM_BOT_TOKEN");
        check(html.contains("<b><i>mundo</i></b>"), "bold+italic: " + html);
        check(html.contains("<b>negrito</b>") && html.contains("<b>forte</b>"), "bold: " + html);
        check(html.contains("<i>italico</i>") && html.contains("<i>suave</i>"), "italic: " + html);
        check(html.contains("<u>sublinhado</u>"), "underline: " + html);
        check(html.contains("<s>tachado</s>"), "strikethrough: " + html);
        check(html.contains("<tg-spoiler>segredo</tg-spoiler>"), "spoiler: " + html);
        check(html.contains("TELEGRAM_BOT_TOKEN") && !html.contains("<i>BOT</i>"), "snake_case broken: " + html);
    }

    static void blocksAndEscaping() {
        String html = TelegramRichText.toHtml("""
                # Titulo Principal
                ## Subtitulo
                ### Secao
                - Item **um**
                * Item <script>x & y</script>
                ---
                """);
        check(html.contains("<b><u>Titulo Principal</u></b>"), "h1: " + html);
        check(html.contains("<b>Subtitulo</b>"), "h2: " + html);
        check(html.contains("<b><i>Secao</i></b>"), "h3: " + html);
        check(html.contains("• Item <b>um</b>"), "bullet: " + html);
        check(html.contains("&lt;script&gt;x &amp; y&lt;/script&gt;"), "HTML escaped: " + html);
        check(html.contains("────────────"), "hr: " + html);
    }

    static void codeBlocks() {
        String html = TelegramRichText.toHtml("""
                Use `a < b && c > d` ou:
                ```java
                if (x < 10 && y > 0) System.out.println("**not bold**");
                ```
                """);
        check(html.contains("<code>a &lt; b &amp;&amp; c &gt; d</code>"), "inline code: " + html);
        check(html.contains("<pre><code class=\"language-java\">if (x &lt; 10 &amp;&amp; y &gt; 0) System.out.println(\"**not bold**\");</code></pre>"),
                "fenced code: " + html);
    }

    static void blockquotes() {
        String shortQ = TelegramRichText.toHtml("> Linha **curta**");
        check(shortQ.equals("<blockquote>Linha <b>curta</b></blockquote>"), "short quote: " + shortQ);

        String longQ = TelegramRichText.toHtml("""
                > Linha 1
                > Linha 2
                > - Bullet no quote
                > Linha 4 bem maior
                """).strip();
        check(longQ.startsWith("<blockquote expandable>") && longQ.contains("• Bullet no quote") && longQ.endsWith("</blockquote>"),
                "expandable quote: " + longQ);
    }

    static void tables() {
        String html = TelegramRichText.toHtml("""
                | Nome | Status |
                | --- | --- |
                | Kiwi | OK |
                | Telegram | Rich <HTML> |
                """).strip();
        check(html.startsWith("<pre>") && html.endsWith("</pre>"), "table pre: " + html);
        check(html.contains("Rich &lt;HTML&gt;") && html.contains("─┼─"), "table formatting/escape: " + html);
    }

    static void links() {
        String html = TelegramRichText.toHtml("[Docs](https://example.com/a&b) e [XSS](javascript:alert(1))");
        check(html.contains("<a href=\"https://example.com/a&amp;b\">Docs</a>"), "https link: " + html);
        check(!html.contains("javascript:") && !html.contains("<a href=\"javascript:"), "unsafe URL not stripped/blocked: " + html);
    }

    static void customEmojis() {
        String raw = "Status: <tg-emoji emoji-id=\"5368324170671202286\">👍</tg-emoji> e [🚀](tg-emoji:5449683594425410231) e ✅";
        String html = TelegramRichText.toHtml(raw, Map.of("✅", "5368324170671202299"));
        check(html.contains("<tg-emoji emoji-id=\"5368324170671202286\">👍</tg-emoji>"), "inline tg-emoji: " + html);
        check(html.contains("<tg-emoji emoji-id=\"5449683594425410231\">🚀</tg-emoji>"), "markdown tg-emoji: " + html);
        check(html.contains("<tg-emoji emoji-id=\"5368324170671202299\">✅</tg-emoji>"), "configured map tg-emoji: " + html);
    }

    static void splitHtmlBalanced() {
        String line = "Bloco com <b>negrito longo e <i>italico</i></b> para testar corte seguro.\n";
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 60; i++) big.append(line);
        String longHtml = "<pre><code class=\"language-txt\">" + "a".repeat(2500) + "\n" + "b".repeat(2500) + "</code></pre>";

        List<String> parts1 = TelegramRichText.splitHtml(big.toString(), 400);
        check(parts1.size() > 5, "expected multiple chunks");
        for (String p : parts1) {
            check(p.length() <= 400, "chunk exceeded 400 chars: " + p.length());
        }

        List<String> parts2 = TelegramRichText.splitHtml(longHtml, 3000);
        check(parts2.size() == 2, "expected 2 chunks for 5000 char pre: " + parts2.size());
        check(parts2.get(0).endsWith("</code></pre>"), "first chunk should close </code></pre>: " + parts2.get(0).substring(Math.max(0, parts2.get(0).length() - 30)));
        check(parts2.get(1).startsWith("<pre><code class=\"language-txt\">"), "second chunk should reopen <pre><code...>");
        check(parts2.get(1).endsWith("</code></pre>"), "second chunk closes cleanly");
    }

    static void pluginHelpersAndManifest() throws Exception {
        check("5104841245755180586".equals(TelegramPlugin.resolveEffectId("confetti")), "confetti effect");
        check("5046509860389126442".equals(TelegramPlugin.resolveEffectId("fire")), "fire effect");
        check(TelegramPlugin.resolveEffectId("invalid-name") == null, "invalid effect rejected");
        check("5104841245755180586".equals(TelegramPlugin.inferEffectId("🎉 Parabéns!", 12345L)), "private chat inferred effect");
        check(TelegramPlugin.inferEffectId("🎉 Grupo", -100123L) == null, "group chat must not attach effect");
        check("⏳ <i>Thinking...</i>".equals(TelegramPlugin.toThinkingHtml("⏳ Thinking...")), "thinking html");

        JsonNode pj = KernelEvent.MAPPER.readTree(java.nio.file.Path.of("projects/t-kiwi/system/telegram/plugin.json").toFile());
        JsonNode props = pj.path("capabilities").path(0).path("inputSchema").path("properties");
        check(props.has("message") && props.has("sessionId") && props.has("effect") && props.has("silent") && props.has("protect"),
                "plugin.json missing expected rich send properties");
    }
}
