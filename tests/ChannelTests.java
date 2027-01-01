///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//JAVA_OPTIONS -Duser.language=pt
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../projects/t-kiwi/system/console/Channel.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ChannelTests — the channel contract (projects/t-kiwi/system/console/Channel.java) with a recording surface:
 * sessions per conversation, deny-by-default, built-in commands, secret capture out of band, file
 * delivery with the answer, owner notifications, and one channel never showing another's sessions.
 *
 * Run from the repository root:   jbang tests/ChannelTests.java
 */
public class ChannelTests {

    static int passed = 0, failed = 0;

    public static void main(String[] args) throws Exception {
        Channel.texts = KernelEvent.MAPPER.readTree(Files.readString(Path.of("projects/t-kiwi/system/telegram/plugin.json"))).path("config").path("texts");   // what a channel says by itself
        test("inbound: allowed user → chat.prompt in its session",        ChannelTests::promptInSession);
        test("inbound: deny-by-default, \"*\" opens, env name per channel", ChannelTests::allowList);
        test("commands: /help local, /reset new session, others to the assistant", ChannelTests::commands);
        test("outbound: only its own sessions reach the surface",       ChannelTests::ownSessionsOnly);
        test("files: delivered with the answer, kept for a background notice; never equipe/", ChannelTests::filesWithAnswer);
        test("files: rendered for the chat — drawing as PNG, document as PDF + original", ChannelTests::filesRendered);
        test("secret: next message goes to the vault, redacted, nudge",  ChannelTests::secretCapture);
        test("secret: concurrent elicitations queue FIFO without overwriting", ChannelTests::secretQueueFifo);
        test("voice: transcribed, prompted; audio deleted; limits, deny, secret", ChannelTests::voice);
        test("voice: answers spoken while the user talks by voice; typed text stops it", ChannelTests::spokenAnswers);
        test("photo: described, prompted with its caption; picture deleted; deny, secret", ChannelTests::photo);
        test("voice: an answer as read aloud — no Markdown, no addresses, long ones cut", ChannelTests::speakable);
        test("owner.notify: allowed users' and seen conversations",     ChannelTests::ownerNotify);
        test("system.error: shown to the owner, except its own",         ChannelTests::systemError);
        test("send: to one session or to every conversation",           ChannelTests::send);
        test("send: a routine's saved chat id / dead session still reaches the owner", ChannelTests::sendDurableTarget);
        test("triage: alive → raw system.error left to it (own still raw); icon on owner.notify", ChannelTests::triageAlive);
        test("quiet hours: her messages wait (across midnight); notices still go", ChannelTests::quietHours);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** Records what the channel showed: "<kind>:<conversation>:<text>". */
    static final class Rec implements Channel.Surface {
        final List<String> shown = new java.util.concurrent.CopyOnWriteArrayList<>();   // a spoken answer arrives from another thread
        @Override public void text(String c, String t)     { shown.add("text:" + c + ":" + t); }
        @Override public void thinking(String c, String s) { shown.add("thinking:" + c + ":" + s); }
        @Override public void response(String c, String t) { shown.add("response:" + c + ":" + t); }
        @Override public void typing(String c, String t)   { shown.add("typing:" + c + ":" + t); }
        @Override public void file(String c, Path f)       { shown.add("file:" + c + ":" + f.getFileName()); }
        @Override public void redact(String c, Object r)   { shown.add("redact:" + c + ":" + r); }
        @Override public void idle(String c)               { shown.add("idle:" + c); }
        @Override public void voice(String c, Path f)      { shown.add("voice:" + c + ":" + f.getFileName() + ":" + Files.exists(f)); }
        String last() { return shown.isEmpty() ? "" : shown.get(shown.size() - 1); }
    }

    static Rec rec;
    static ByteArrayOutputStream bus;

    static Channel channel(String allowed) {
        rec = new Rec();
        bus = new ByteArrayOutputStream();
        return new Channel("chatx", "cx", allowed, rec, () -> bus);
    }

    /** The vault answers what the channel sent it (channels before 2027 did not wait for it). */
    static void vaultConfirms(Channel ch) throws Exception {
        for (JsonNode e : published()) if (e.path("type").asText().equals("capability.invoke") && e.hasNonNull("correlationId"))
            ch.handle(KernelEvent.withCorrelation("capability.result", "{\"result\":\"stored\"}", "vault", e.path("correlationId").asText(), "cx-1"));
    }

    /** Said to the person: by the channel, or by the assistant, told of it in one prompt (and then only it). */
    static boolean told(String line, String note) throws Exception {
        List<JsonNode> evs = published();
        boolean ok = evs.isEmpty() ? rec.last().contains(line) : evs.size() == 1 && payload(evs.get(0)).path("text").asText().contains(note);
        bus.reset();
        return ok;
    }

    static void promptInSession() throws Exception {
        var ch = channel("42");
        ch.inbound("42", "42", "  olá Kiwi  ", null);
        var ev = published().get(0);
        check(ev.path("type").asText().equals("chat.prompt") && ev.path("sessionId").asText().equals("cx-42")
                && ev.path("source").asText().equals("chatx"), "prompt: " + ev);
        check(payload(ev).path("text").asText().equals("olá Kiwi"), "text trimmed: " + ev);
        check(ch.conversation("cx-42").equals("42") && ch.session("42").equals("cx-42"), "stable mapping");
    }

    static void allowList() throws Exception {
        var ch = channel(null);
        ch.inbound("7", "7", "oi", null);
        check(published().isEmpty() && rec.last().startsWith("text:7:") && rec.last().substring(7).contains("7"), "denied, told the id: " + rec.last());
        channel(" 1, 2 ").inbound("2", "2", "oi", null);
        check(published().size() == 1, "listed user allowed");
        channel("*").inbound("99", "99", "oi", null);
        check(published().size() == 1, "* opens");
        check(Channel.allowListEnv("telegram").equals("TELEGRAM_ALLOWED_USERS") && Channel.allowListEnv("my-chat").equals("MY_CHAT_ALLOWED_USERS"), "env name");
    }

    static void commands() throws Exception {
        var ch = channel("1");
        ch.inbound("1", "1", "/help", null);
        check(published().isEmpty() && rec.last().contains("/reset"), "help is local");
        String before = ch.session("1");
        ch.inbound("1", "1", "/reset", null);
        String after = ch.session("1");
        check(!after.equals(before) && after.startsWith("cx-1-") && ch.conversation(before) == null && ch.conversation(after).equals("1"),
                "reset: " + before + " → " + after);
        ch.inbound("1", "1", "/status do objetivo", null);
        var ev = published().get(0);
        check(payload(ev).path("text").asText().equals("/status do objetivo") && ev.path("sessionId").asText().equals(after),
                "unknown command goes to the assistant in the new session: " + ev);
    }

    static void ownSessionsOnly() throws Exception {
        var ch = channel("1");
        ch.session("1");
        check(!ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"de outro canal\"}", "assistant", "tg-5")), "other session ignored");
        check(!ch.handle(KernelEvent.of("chat.response", "{\"response\":\"sem sessão\"}", "assistant")), "sessionless ignored");
        check(rec.shown.isEmpty(), "nothing shown: " + rec.shown);
        ch.handle(KernelEvent.withSession("chat.thinking", "{\"status\":\"⏳ pensando\"}", "assistant", "cx-1"));
        ch.handle(KernelEvent.withSession("chat.typing", "{\"text\":\"...\"}", "assistant", "cx-1"));
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"pronto\"}", "assistant", "cx-1"));
        check(rec.shown.equals(List.of("thinking:1:⏳ pensando", "typing:1:...", "idle:1", "response:1:pronto")), "shown: " + rec.shown);
    }

    static void filesWithAnswer() throws Exception {
        var ch = channel("1");
        ch.session("1");
        Path dir = Files.createTempDirectory("mk8ch");
        Path f = Files.writeString(dir.resolve("relatorio.md"), "x"), hidden = Files.writeString(dir.resolve(".draft"), "x");
        Path team = Files.writeString(Files.createDirectories(dir.resolve("equipe")).resolve("licoes.md"), "x");
        for (Path p : List.of(f, hidden, team, dir.resolve("apagado.md")))
            ch.handle(KernelEvent.withSession("workspace.file.updated", "{\"path\":" + KernelEvent.MAPPER.writeValueAsString(p.toString()) + "}", "tool-filesystem", "cx-1"));
        check(rec.shown.isEmpty(), "files wait for the answer");
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"Continuo em segundo plano.\"}", "assistant", "cx-1"));
        check(rec.shown.stream().noneMatch(s -> s.startsWith("file:")), "background notice keeps them");
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"Aqui está.\"}", "assistant", "cx-1"));
        check(rec.last().equals("file:1:relatorio.md") && rec.shown.stream().filter(s -> s.startsWith("file:")).count() == 1,
                "only the real, visible file: " + rec.shown);
    }

    static void filesRendered() throws Exception {
        var ch = channel("1");
        ch.session("1");
        Path dir = Files.createTempDirectory("mk8ch");
        List<String> asked = new ArrayList<>();
        ch.renderWith((src, format) -> {
            asked.add(src.getFileName() + ">" + format);
            if (src.getFileName().toString().startsWith("quebrado")) return null;          // the render failed
            try { return Files.writeString(dir.resolve(Channel.baseName(src.getFileName().toString()) + "." + format), "r"); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
        for (String n : List.of("grafico.vl.json", "fluxo.mmd", "artigo.md", "quebrado.svg", "foto.png", "dados.csv", "logo.svg", "logo.png")) {
            Path f = Files.writeString(dir.resolve(n), "x");
            ch.handle(KernelEvent.withSession("workspace.file.updated", "{\"path\":" + KernelEvent.MAPPER.writeValueAsString(f.toString()) + "}", "tool-x", "cx-1"));
        }
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"Pronto.\"}", "assistant", "cx-1"));
        List<String> files = rec.shown.stream().filter(x -> x.startsWith("file:1:")).map(x -> x.substring(7)).toList();
        check(files.equals(List.of("grafico.png", "fluxo.png", "artigo.pdf", "artigo.md", "quebrado.svg", "foto.png", "dados.csv", "logo.png")),
                "sent: " + files);
        check(asked.equals(List.of("grafico.vl.json>png", "fluxo.mmd>png", "artigo.md>pdf", "quebrado.svg>png")),
                "logo.svg came with its PNG, so it is not rendered again: " + asked);
        var plain = channel("1");                                                  // no renderer: as before
        plain.session("1");
        plain.handle(KernelEvent.withSession("workspace.file.updated", "{\"path\":" + KernelEvent.MAPPER.writeValueAsString(dir.resolve("fluxo.mmd").toString()) + "}", "tool-x", "cx-1"));
        plain.handle(KernelEvent.withSession("chat.response", "{\"response\":\"ok\"}", "assistant", "cx-1"));
        check(rec.last().equals("file:1:fluxo.mmd"), "without a renderer the original goes: " + rec.shown);
        check(Channel.renderedAs("A.SVG").equals("png") && Channel.renderedAs("r.html").equals("pdf") && Channel.renderedAs("x.json") == null, "renderedAs");
    }

    static void secretCapture() throws Exception {
        var ch = channel("1");
        ch.session("1");
        check(!ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"tg-9\",\"key\":\"K\",\"prompt\":\"?\"}", "vault")), "other channel's elicit ignored");
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"BRAVE_API_KEY\",\"prompt\":\"Sua chave Brave:\"}", "vault"));
        check(rec.last().contains("Sua chave Brave:"), "asked: " + rec.last());
        ch.inbound("1", "1", "s3cr3t", 77);
        vaultConfirms(ch);
        List<JsonNode> evs = published();
        check(evs.size() == 2, "a vault invoke and a nudge: " + evs);
        JsonNode set = payload(evs.get(0));
        check(evs.get(0).path("type").asText().equals("capability.invoke") && set.path("name").asText().equals("secret.set")
                && set.path("input").path("key").asText().equals("BRAVE_API_KEY") && set.path("input").path("value").asText().equals("s3cr3t"), "to the vault: " + set);
        check(evs.get(1).path("type").asText().equals("chat.prompt") && !evs.get(1).toString().contains("s3cr3t")
                && payload(evs.get(1)).path("text").asText().equals(Channel.SECRET_NUDGE), "nudge without the value: " + evs.get(1));
        check(rec.shown.contains("redact:1:77"), "message erased");
        ch.inbound("1", "1", "agora normal", null);
        check(payload(published().get(2)).path("text").asText().equals("agora normal"), "capture was one message only");
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"K\"}", "vault"));
        bus.reset();
        ch.inbound("1", "1", "/cancel", null);
        check(published().stream().noneMatch(e -> e.path("type").asText().equals("capability.invoke")) && told("cancelada", "gave up"), "/cancel sends nothing to the vault");
    }

    static void secretQueueFifo() throws Exception {
        var ch = channel("1");
        ch.session("1");
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"K1\",\"prompt\":\"Informe K1:\"}", "vault"));
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"K2\",\"prompt\":\"Informe K2:\"}", "vault"));
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"K2\",\"prompt\":\"Dup K2:\"}", "vault"));
        check(rec.shown.size() == 1 && rec.last().contains("Informe K1:"), "only first prompt shown initially: " + rec.shown);

        ch.inbound("1", "1", "val1", 10);
        vaultConfirms(ch);
        List<JsonNode> evs1 = published();
        check(evs1.size() == 1, "only secret.set for K1, no premature nudge: " + evs1);
        check(payload(evs1.get(0)).path("input").path("key").asText().equals("K1")
                && payload(evs1.get(0)).path("input").path("value").asText().equals("val1"), "K1 saved first: " + evs1);
        check(rec.last().contains("Informe K2:"), "second prompt shown after K1 saved: " + rec.shown);

        bus.reset();
        ch.inbound("1", "1", "val2", 11);
        vaultConfirms(ch);
        List<JsonNode> evs2 = published();
        check(evs2.size() == 2, "secret.set for K2 then nudge: " + evs2);
        check(payload(evs2.get(0)).path("input").path("key").asText().equals("K2")
                && payload(evs2.get(0)).path("input").path("value").asText().equals("val2"), "K2 saved second: " + evs2);
        check(evs2.get(1).path("type").asText().equals("chat.prompt")
                && payload(evs2.get(1)).path("text").asText().equals(Channel.SECRET_NUDGE), "nudge after queue drains: " + evs2);

        // /cancel clears the whole queue
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"A\",\"prompt\":\"A?\"}", "vault"));
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"B\",\"prompt\":\"B?\"}", "vault"));
        bus.reset();
        ch.inbound("1", "1", "/cancel", null);
        check(told("cancelada", "gave up"), "/cancel clears queue");
        ch.inbound("1", "1", "normal msg", null);
        check(published().size() == 1 && published().get(0).path("type").asText().equals("chat.prompt")
                && payload(published().get(0)).path("text").asText().equals("normal msg"), "no leftover secret after /cancel");
    }

    static void voice() throws Exception {
        Path dir = Files.createTempDirectory("mk8voz");
        List<String> heard = new ArrayList<>();
        Channel.Download rec1 = () -> Files.writeString(dir.resolve("v.ogg"), "audio");
        var ch = channel("1");
        ch.voice("1", "1", "pt-br", 5, rec1);
        check(told("estão disponíveis", "tool-audio"), "no transcriber: told, nothing sent: " + rec.shown);
        ch.transcribeWith((f, lang) -> { heard.add(Files.readString(f) + "@" + lang); return "  /reset qual a previsão?  "; });
        ch.voice("1", "1", "pt-br", 5, rec1);
        var ev = published().get(0);
        check(ev.path("type").asText().equals("chat.prompt") && payload(ev).path("text").asText().equals("/reset qual a previsão?")
                && ev.path("sessionId").asText().equals("cx-1"), "prompted as typed, never a command: " + ev);
        check(rec.shown.stream().noneMatch(s -> s.contains("/reset qual a previsão?")) && heard.equals(List.of("audio@pt-br")), "no transcription echo: " + rec.shown);
        check(!Files.exists(dir.resolve("v.ogg")), "audio deleted after");
        bus.reset();
        ch.voice("1", "1", "pt-br", Channel.MAX_VOICE_SECONDS + 1, () -> { throw new AssertionError("must not download"); });
        check(told("10 min", "10 min"), "too long, not downloaded: " + rec.last());
        ch.transcribeWith((f, lang) -> { throw new IllegalStateException("HTTP 401"); });
        ch.voice("1", "1", "pt-br", 5, rec1);
        check(told("HTTP 401", "HTTP 401") && !Files.exists(dir.resolve("v.ogg")),
                "failure told, typing stopped, audio deleted: " + rec.shown);
        ch.transcribeWith((f, lang) -> " ");
        ch.voice("1", "1", "pt-br", 5, rec1);
        check(told("Não entendi", "nothing could be understood"), "silence: " + rec.last());
        ch.voice("1", "9", "pt-br", 5, () -> { throw new AssertionError("must not download"); });
        check(published().isEmpty() && rec.last().contains("9"), "denied before download: " + rec.last());
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"K\"}", "vault"));
        ch.voice("1", "1", "pt-br", 5, () -> { throw new AssertionError("must not download"); });
        check(published().isEmpty() && rec.last().contains("como texto"), "no secret by voice: " + rec.last());
        ch.inbound("1", "1", "s3cr3t", null);
        check(payload(published().get(0)).path("name").asText().equals("secret.set"), "the capture still waits for the typed secret");
    }

    static void photo() throws Exception {
        Path dir = Files.createTempDirectory("mk8foto");
        Channel.Download got = () -> Files.writeString(dir.resolve("f.jpg"), "jpeg");
        var ch = channel("1");
        ch.photo("1", "1", "", got);
        check(told("tool-vision", "tool-vision"), "no describer: told what to install: " + rec.shown);
        List<String> seen = new ArrayList<>();
        ch.describeWith((f, q) -> { seen.add(Files.readString(f)); return " Uma despensa.\n- arroz: 1 pacote "; });
        ch.photo("1", "1", " /reset o que falta? ", got);
        var ev = published().get(0);
        check(ev.path("type").asText().equals("chat.prompt") && ev.path("sessionId").asText().equals("cx-1")
                && payload(ev).path("text").asText().equals("📷 (foto) Uma despensa.\n- arroz: 1 pacote\n\n/reset o que falta?"),
                "prompted as text with the caption, never a command: " + ev);
        check(seen.equals(List.of("jpeg")) && !Files.exists(dir.resolve("f.jpg")), "described, then deleted");
        bus.reset();
        ch.describeWith((f, q) -> { throw new IllegalStateException("HTTP 402"); });
        ch.photo("1", "1", "", got);
        check(told("HTTP 402", "HTTP 402") && !Files.exists(dir.resolve("f.jpg")), "failure told, deleted: " + rec.last());
        ch.photo("1", "9", "", () -> { throw new AssertionError("must not download"); });
        check(published().isEmpty() && rec.last().contains("9"), "denied before download");
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"cx-1\",\"key\":\"K\"}", "vault"));
        ch.photo("1", "1", "", () -> { throw new AssertionError("must not download"); });
        check(published().isEmpty() && rec.last().contains("como texto"), "no secret by photo: " + rec.last());
    }

    static void spokenAnswers() throws Exception {
        Path dir = Files.createTempDirectory("mk8fala");
        List<String> said = java.util.Collections.synchronizedList(new ArrayList<>());
        var ch = channel("1");
        ch.transcribeWith((f, lang) -> "que horas são?");
        ch.speakWith((text, lang) -> { said.add(lang + ":" + text); return Files.writeString(dir.resolve("r" + said.size() + ".mp3"), "mp3"); });
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"antes\"}", "assistant", ch.session("1")));
        check(said.isEmpty(), "typed conversation: text only");
        ch.voice("1", "1", "pt-br", 2, () -> Files.writeString(dir.resolve("v.ogg"), "a"));
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"Hoje faz **20 °C** em Brasília.\"}", "assistant", "cx-1"));
        waitFor(() -> rec.shown.stream().anyMatch(s -> s.startsWith("voice:")));
        check(said.equals(List.of("pt-br:Hoje faz 20 °C em Brasília.")), "spoken in the user's language, plain: " + said);
        check(rec.shown.stream().noneMatch(s -> s.startsWith("response:1:Hoje")) && rec.shown.contains("voice:1:r1.mp3:true"),
                "voice only for plain/short reply: " + rec.shown);
        waitFor(() -> !Files.exists(dir.resolve("r1.mp3")));
        check(!Files.exists(dir.resolve("r1.mp3")), "spoken file deleted after sending");
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"São **20h42** — [fonte](https://x.y)\"}", "assistant", "cx-1"));
        waitFor(() -> rec.shown.stream().anyMatch(s -> s.contains("r2.mp3")));
        check(rec.shown.contains("response:1:São **20h42** — [fonte](https://x.y)") && rec.shown.contains("voice:1:r2.mp3:true"),
                "links keep written text alongside voice: " + rec.shown);
        waitFor(() -> !Files.exists(dir.resolve("r2.mp3")));
        ch.inbound("1", "1", "agora por texto", null);
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"ok\"}", "assistant", "cx-1"));
        Thread.sleep(200);
        check(said.size() == 2, "typed text switches back to text only: " + said);
        ch.voice("1", "1", "en", 2, () -> Files.writeString(dir.resolve("v.ogg"), "a"));
        ch.speakWith((text, lang) -> { throw new IllegalStateException("HTTP 402"); });
        int before = rec.shown.size();
        ch.handle(KernelEvent.withSession("chat.response", "{\"response\":\"ok\"}", "assistant", "cx-1"));
        waitFor(() -> rec.shown.size() >= before + 2);
        check(rec.shown.subList(before, rec.shown.size()).equals(List.of("idle:1", "response:1:ok")), "a failed voice falls back to text: " + rec.shown);
    }

    static void speakable() throws Exception {
        String md = "## Previsão\n\n- **Amanhã**: chuva leve, `26 °C`\n- Fonte: [Open-Meteo](https://open-meteo.com) https://a.b/c\n\n```json\n{}\n```\n![img](x.png)";
        check(Channel.speakable(md).equals("Previsão\nAmanhã: chuva leve, 26 °C\nFonte: Open-Meteo"), "plain: [" + Channel.speakable(md) + "]");
        String longText = "Frase número um bem comprida. ".repeat(80);
        String s = Channel.speakable(longText);
        check(s.length() <= Channel.MAX_SPOKEN_CHARS + 40 && s.endsWith("O resto está na mensagem escrita.") && s.contains("comprida.\nO resto"),
                "long answer cut at a sentence: " + s.length());
        check(Channel.speakable("") .isEmpty() && Channel.speakable(null).isEmpty(), "empty");
    }

    static void waitFor(java.util.function.BooleanSupplier cond) throws InterruptedException {
        for (int i = 0; i < 100 && !cond.getAsBoolean(); i++) Thread.sleep(20);
    }

    static void quietHours() throws Exception {
        check("07:00".equals(Channel.quietUntil("21:00-07:00", java.time.LocalTime.of(23, 0)))
                && "07:00".equals(Channel.quietUntil("21:00-07:00", java.time.LocalTime.of(6, 59)))
                && Channel.quietUntil("21:00-07:00", java.time.LocalTime.of(7, 0)) == null
                && "14:00".equals(Channel.quietUntil("13:00-14:00", java.time.LocalTime.of(13, 30)))
                && Channel.quietUntil("13:00-14:00", java.time.LocalTime.of(20, 0)) == null
                && Channel.quietUntil("", java.time.LocalTime.of(23, 0)) == null, "the hours");
        var ch = channel("");
        ch.policy(KernelEvent.MAPPER.readTree("""
                {"principals": [
                  {"id": "dono", "name": "Gazolla", "notices": true, "accounts": ["chatx:42"], "sessions": ["cx-42"], "areas": ["dono"]},
                  {"id": "bia", "name": "Bia", "accounts": ["chatx:99"], "sessions": ["cx-99"], "areas": ["bia"], "quiet": "21:00-07:00"}]}"""));
        try {
            Channel.clock = () -> java.time.LocalTime.of(22, 0);
            ch.inbound("99", "99", "oi Kiwi", null);
            check(published().isEmpty() && rec.last().equals("text:99:🌙 Hora de descansar, Bia — eu volto às 07:00."), "she waits: " + rec.last());
            ch.inbound("42", "42", "oi", null);
            check(published().size() == 1, "the adult talks");
            rec.shown.clear();
            ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"remédio\",\"to\":\"bia\"}", "family-care"));
            check(rec.shown.stream().anyMatch(x -> x.startsWith("text:99:") && x.contains("remédio")), "a notice to her still goes: " + rec.shown);
            ch.inbound("99", "99", "/visto abc", null);
            check(published().stream().anyMatch(e -> e.path("type").asText().equals("notice.ack")), "her Visto still counts");
            Channel.clock = () -> java.time.LocalTime.of(7, 0);
            ch.inbound("99", "99", "bom dia", null);
            check(published().stream().anyMatch(e -> e.path("type").asText().equals("chat.prompt")), "in the morning she talks");
        } finally {
            Channel.clock = java.time.LocalTime::now;
        }
    }

    static void ownerNotify() throws Exception {
        var ch = channel("1,2");
        ch.session("3");                                            // a conversation seen since start
        ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"steward pede aprovação\"}", "budget"));
        check(rec.shown.equals(List.of("text:1:🔔 steward pede aprovação", "text:2:🔔 steward pede aprovação", "text:3:🔔 steward pede aprovação")),
                "every owner conversation once: " + rec.shown);
        ch.session("1");
        rec.shown.clear();
        ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"x\"}", "budget"));
        check(rec.shown.size() == 3, "an allowed user's conversation is not counted twice: " + rec.shown);
    }

    static void systemError() throws Exception {
        var ch = channel("1");
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"MCP\",\"message\":\"notes failed to start\"}", "kernel"));
        check(rec.shown.equals(List.of("text:1:⚠️ MCP: notes failed to start")), "shown: " + rec.shown);
        rec.shown.clear();
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"CHATX\",\"message\":\"token refused\"}", "kernel"));
        check(rec.shown.isEmpty(), "a channel does not show its own problem (it may be what cannot deliver): " + rec.shown);
    }

    static void send() throws Exception {
        var ch = channel("1");
        ch.session("1");
        ch.session("5");
        check(ch.send("oi", "cx-5").equals("sent") && rec.last().equals("text:5:oi"), "one session");
        check(ch.send("todos", null).equals("sent to 2 conversation(s)"), "every conversation");
        try { ch.send("x", "tg-1"); check(false, "unknown session must fail"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("tg-1"), e.getMessage()); }
    }

    static void triageAlive() throws Exception {
        var ch = channel("1");
        ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"🔧 #3 A rotina x falhou\",\"icon\":\"\"}", "triage"));
        check(rec.last().equals("text:1:🔧 #3 A rotina x falhou"), "no 🔔 when the note brings its icon: " + rec.last());
        ch.handle(KernelEvent.of("triage.alive", "{\"seconds\":60}", "triage"));
        rec.shown.clear();
        check(ch.handle(KernelEvent.of("system.error", "{\"source\":\"MCP\",\"message\":\"down\"}", "kernel")), "taken");
        check(rec.shown.isEmpty(), "the triage tells it, not the channel: " + rec.shown);
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"triage\",\"message\":\"state not saved\"}", "kernel"));
        check(rec.shown.equals(List.of("text:1:⚠️ triage: state not saved")), "the triage's own problem comes raw: " + rec.shown);
        ch.triageUntil = 0;                                          // it stopped beating
        rec.shown.clear();
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"MCP\",\"message\":\"down\"}", "kernel"));
        check(rec.shown.equals(List.of("text:1:⚠️ MCP: down")), "without the triage, raw again: " + rec.shown);
    }

    /** A routine saves its target once and runs after restarts and /reset, when no session is live. */
    static void sendDurableTarget() throws Exception {
        var ch = channel("123456789");                              // fresh start: no session seen yet
        check(ch.send("a", "123456789").equals("sent") && rec.last().equals("text:123456789:a"), "chat id: " + rec.last());
        check(ch.send("b", "cx-123456789").equals("sent") && rec.last().equals("text:123456789:b"), "stable session");
        check(ch.send("c", "cx-123456789-1a2b3c4d").equals("sent") && rec.last().equals("text:123456789:c"), "old /reset session");
        for (String other : List.of("999", "cx-999", "cx-1234567891", "tg-123456789", "-100123")) {
            try { ch.send("x", other); check(false, "not an owner conversation must fail: " + other); }
            catch (IllegalArgumentException e) { check(e.getMessage().contains(other), e.getMessage()); }
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    static List<JsonNode> published() throws Exception {
        List<JsonNode> list = new ArrayList<>();
        var in = new ByteArrayInputStream(bus.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) list.add(KernelEvent.MAPPER.readTree(f));
        return list;
    }

    static JsonNode payload(JsonNode ev) throws Exception { return KernelEvent.MAPPER.readTree(ev.path("payload").asText()); }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
