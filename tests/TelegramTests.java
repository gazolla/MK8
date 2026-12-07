///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//DEPS com.github.pengrad:java-telegram-bot-api:8.3.0
//SOURCES ../projects/Kiwi/system/telegram/TelegramPlugin.java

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

    public static void main(String[] args) {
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

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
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

        JsonNode pj = KernelEvent.MAPPER.readTree(java.nio.file.Path.of("projects/Kiwi/system/telegram/plugin.json").toFile());
        JsonNode props = pj.path("capabilities").path(0).path("inputSchema").path("properties");
        check(props.has("message") && props.has("sessionId") && props.has("effect") && props.has("silent") && props.has("protect"),
                "plugin.json missing expected rich send properties");
    }
}
