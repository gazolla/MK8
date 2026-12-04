///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//DEPS com.github.pengrad:java-telegram-bot-api:8.3.0
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/Log.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/Channel.java
//SOURCES ../../helpers/Workspace.java

import com.fasterxml.jackson.databind.JsonNode;
import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.model.Message;
import com.pengrad.telegrambot.model.Update;
import com.pengrad.telegrambot.model.request.ChatAction;
import com.pengrad.telegrambot.model.request.ParseMode;
import com.pengrad.telegrambot.request.*;
import com.pengrad.telegrambot.response.GetMeResponse;
import com.pengrad.telegrambot.response.GetUpdatesResponse;

import java.io.OutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TelegramPlugin — Telegram Bot channel for the Kiwi distro (pengrad 8.3.0, long-polling).
 *
 * A channel under the shared contract (helpers/Channel.java): sessions, the allow-list, secret
 * capture, built-in commands, file delivery and owner notifications live there. This class only
 * knows Telegram: polling updates into {@link Channel#inbound}, and the {@link Channel.Surface} —
 * Markdown messages split at 4000 chars, the status message edited into the answer, the typing
 * indicator, photos/documents, deleting a captured secret. Sessions keep the "tg-<chatId>" form.
 *
 * Required env: TELEGRAM_BOT_TOKEN
 * Access env:   TELEGRAM_ALLOWED_USERS — comma-separated Telegram user IDs (deny-by-default;
 *               "*" deliberately opens it to anyone). A private chat's id is the user id.
 */
public class TelegramPlugin {

    static final String BOT_TOKEN = System.getenv("TELEGRAM_BOT_TOKEN");

    static final Map<Long, TypingLoop> typingLoops = new ConcurrentHashMap<>();
    static final Map<Long, Integer>    thinkingMsg = new ConcurrentHashMap<>(); // chatId → status messageId

    static volatile TelegramBot  bot;
    static volatile String       pluginId = "telegram";
    static volatile OutputStream globalOut;
    static volatile Channel      channel;
    static final AtomicBoolean   polling = new AtomicBoolean(false);

    record TypingLoop(Thread thread, AtomicBoolean cancelled) {
        void stop() { cancelled.set(true); thread.interrupt(); }
    }

    /** How Telegram shows things; conversations are chat ids. */
    static final Channel.Surface SURFACE = new Channel.Surface() {
        @Override public void text(String c, String text) { sendMessage(Long.parseLong(c), text); }
        @Override public void thinking(String c, String status) {
            long chatId = Long.parseLong(c);
            stopTypingLoop(chatId);
            Integer msgId = thinkingMsg.get(chatId);       // one status line per request: edit it in place
            if (msgId != null) {
                var edit = bot.execute(new EditMessageText(chatId, msgId, status));
                if (edit.isOk() || String.valueOf(edit.description()).contains("not modified")) return;
            }
            var resp = bot.execute(new SendMessage(chatId, status));
            if (resp.isOk()) thinkingMsg.put(chatId, resp.message().messageId());
        }
        @Override public void response(String c, String text) {
            long chatId = Long.parseLong(c);
            Integer msgId = thinkingMsg.remove(chatId);
            if (msgId != null && text != null && text.length() <= 4096
                    && bot.execute(new EditMessageText(chatId, msgId, text)).isOk()) return;
            sendMessage(chatId, text);
        }
        @Override public void typing(String c, String chunk) {
            long chatId = Long.parseLong(c);
            if (!thinkingMsg.containsKey(chatId)) startTypingLoop(chatId);
        }
        @Override public void file(String c, Path f) { sendFile(Long.parseLong(c), f); }
        @Override public void redact(String c, Object ref) {
            if (ref instanceof Integer id) try { bot.execute(new DeleteMessage(Long.parseLong(c), id)); } catch (Exception ignored) {}
        }
        @Override public void idle(String c) { stopTypingLoop(Long.parseLong(c)); }
    };

    // ── Main ──────────────────────────────────────────────────────────────────

    public static void main(String[] args) throws Exception {
        pluginId = PluginConfig.load("plugin.json").id();
        Log.configure(pluginId.toUpperCase(), null);               // stdout until connected (then also the bus)

        if (BOT_TOKEN == null || BOT_TOKEN.isBlank()) {
            // Stay connected but idle so the boot watch doesn't tear the system down when the
            // token is absent — Telegram is opt-in via TELEGRAM_BOT_TOKEN.
            System.err.println("[TELEGRAM] TELEGRAM_BOT_TOKEN not set — running idle (no polling).");
            PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, (json, out) -> { /* idle */ });
            return;
        }

        // OkHttp read timeout must exceed the long-poll timeout (30 s)
        var okHttp = new okhttp3.OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(35, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build();
        bot = new TelegramBot.Builder(BOT_TOKEN).okHttpClient(okHttp).build();
        if (!tokenAccepted()) {
            // A refused token does not get better by retrying: say so once and stay idle (exiting would
            // only make the kernel restart us in a loop). Boot shows ERROR lines in the terminal.
            PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, (json, out) -> { /* idle */ }, TelegramPlugin::connected);
            return;
        }
        channel = new Channel(pluginId, "tg", System.getenv(Channel.allowListEnv(pluginId)), SURFACE, () -> globalOut)
                .restrictFilesTo(Workspace.ROOT);

        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, TelegramPlugin::handle, TelegramPlugin::connected);
    }

    /** getMe: false only when Telegram refuses the token (401/404); a network error is left to the poll loop. */
    static boolean tokenAccepted() {
        try {
            GetMeResponse me = bot.execute(new GetMe());
            if (me.isOk()) { log("Bot @" + me.user().username() + " accepted the token."); return true; }
            if (fatal(me.errorCode())) { error(refusal(me.errorCode(), me.description())); return false; }
            error("getMe: " + me.errorCode() + " " + me.description());
        } catch (Exception e) {
            error("could not reach Telegram (" + e.getMessage() + ") — will keep trying");
        }
        return true;
    }

    /** 401 Unauthorized / 404 Not Found: the token itself is wrong. */
    static boolean fatal(int code) { return code == 401 || code == 404; }

    static String refusal(int code, String description) {
        return switch (code) {
            case 401, 404 -> "Telegram refused TELEGRAM_BOT_TOKEN (" + code + " " + description + "): the token is wrong or was "
                    + "revoked. Get the current one from @BotFather, set it in this terminal and start again.";
            case 409 -> "Telegram says another program is reading this bot (409 " + description + "): another Kiwi, "
                    + "or a webhook. Stop it (dev/Stop.java, or deleteWebhook) — messages will not arrive until then.";
            default  -> "Telegram refused the request (" + code + " " + description + ")";
        };
    }

    // ── Kernel → handler (PluginBase auto-handles capability.bid.request) ──────

    static void handle(String json, OutputStream out) throws Exception {
        globalOut = out;
        KernelEvent ev = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        switch (ev.type()) {
            case "plugin.ready" -> {
                if (polling.compareAndSet(false, true)) {
                    log("Connected.");
                    Thread.ofVirtual().start(() -> pollLoop(out));
                }
            }
            case "capability.system.telegram.send" -> handleTelegramSend(ev, out);
            default -> channel.handle(ev);
        }
    }

    // ── Long-poll loop (Telegram → kernel) ────────────────────────────────────

    static void pollLoop(OutputStream out) {
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        int[] offset = {0};
        String lastProblem = null;                       // log a problem when it starts, not on every retry
        while (!Thread.currentThread().isInterrupted()) {
            String problem = null;
            try {
                GetUpdatesResponse resp = bot.execute(
                        new GetUpdates().limit(100).offset(offset[0]).timeout(30));
                if (resp.isOk()) {
                    if (resp.updates() != null)
                        for (Update u : resp.updates()) {
                            offset[0] = u.updateId() + 1;
                            final Update upd = u;
                            executor.submit(() -> handleUpdate(upd));
                        }
                } else {
                    problem = refusal(resp.errorCode(), resp.description());
                    if (fatal(resp.errorCode())) { error(problem + " Polling stopped."); return; }
                }
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) break;
                problem = "poll failed: " + e.getMessage();
            }
            if (problem == null) {
                if (lastProblem != null) log("Polling works again.");
            } else {
                if (!problem.equals(lastProblem)) error(problem);
                try { Thread.sleep(3_000); } catch (InterruptedException ie) { break; }
            }
            lastProblem = problem;
        }
    }

    static void handleUpdate(Update update) {
        try {
            Message msg = update.message();
            if (msg == null || msg.text() == null) return;
            long chatId = msg.chat().id();
            long userId = msg.from() != null ? msg.from().id() : chatId;
            String text = msg.text().trim();
            if (!text.startsWith("/") && channel.allowed(String.valueOf(userId))) startTypingLoop(chatId);
            channel.inbound(String.valueOf(chatId), String.valueOf(userId), text, msg.messageId());
            log("→ inbound chatId=" + chatId);
        } catch (Exception e) {
            log("handleUpdate error: " + e.getMessage());
        }
    }

    // ── system.telegram.send capability ───────────────────────────────────────

    static void handleTelegramSend(KernelEvent event, OutputStream out) {
        try {
            JsonNode input = KernelEvent.MAPPER.readTree(event.payload());
            if (input.has("input")) input = input.get("input");
            String result = channel.send(input.path("message").asText(""), input.path("sessionId").asText(null));
            PluginBase.publish(KernelEvent.withCorrelation("capability.result",
                KernelEvent.MAPPER.writeValueAsString(Map.of("result", result)),
                pluginId, event.correlationId(), event.sessionId()), out);
        } catch (Exception e) {
            PluginBase.publishSafe(KernelEvent.withCorrelation("capability.error",
                Channel.json(Map.of("reason", String.valueOf(e.getMessage()))),
                pluginId, event.correlationId(), event.sessionId()), out);
        }
    }

    // ── Typing indicator ──────────────────────────────────────────────────────

    static void startTypingLoop(long chatId) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Thread t = Thread.ofVirtual().unstarted(() -> {
            while (!cancelled.get()) {
                try {
                    bot.execute(new SendChatAction(chatId, ChatAction.typing));
                    Thread.sleep(4_000);
                } catch (InterruptedException e) {
                    break;
                } catch (RuntimeException e) {
                    if (cancelled.get()) break; // OkHttp may wrap interrupt as RuntimeException
                }
            }
        });
        TypingLoop old = typingLoops.put(chatId, new TypingLoop(t, cancelled));
        if (old != null) old.stop();
        t.start();
    }

    static void stopTypingLoop(long chatId) {
        TypingLoop loop = typingLoops.remove(chatId);
        if (loop != null) loop.stop();
    }

    static void sendFile(long chatId, Path file) {
        String name = file.getFileName().toString().toLowerCase();
        boolean tryPhoto = name.endsWith(".jpg") || name.endsWith(".jpeg")
                        || name.endsWith(".png") || name.endsWith(".gif") || name.endsWith(".webp");
        java.io.File f = file.toFile();
        if (tryPhoto) {
            var resp = bot.execute(new SendPhoto(chatId, f));
            if (resp.isOk()) { log("sendFile OK (photo): " + file.getFileName()); return; }
            log("sendFile photo failed (" + resp.errorCode() + "), falling back to document");
        }
        var resp = bot.execute(new SendDocument(chatId, f));
        if (resp.isOk()) log("sendFile OK (document): " + file.getFileName());
        else log("sendFile FAILED: " + resp.errorCode() + " — " + resp.description());
    }

    // ── Send text message ─────────────────────────────────────────────────────

    static void sendMessage(long chatId, String text) {
        if (text == null || text.isBlank()) return;
        for (String chunk : splitMessage(text, 4000)) {
            var resp = bot.execute(new SendMessage(chatId, chunk).parseMode(ParseMode.Markdown));
            if (!resp.isOk()) resp = bot.execute(new SendMessage(chatId, chunk)); // Markdown rejected → plain
            if (!resp.isOk()) Log.warn("reply to chat " + chatId + " not delivered: " + resp.errorCode() + " " + resp.description());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    static List<String> splitMessage(String text, int maxLen) {
        if (text.length() <= maxLen) return List.of(text);
        List<String> chunks = new ArrayList<>();
        while (text.length() > maxLen) {
            int cut = text.lastIndexOf('\n', maxLen);
            if (cut < maxLen / 2) cut = maxLen;
            chunks.add(text.substring(0, cut));
            text = text.substring(cut).stripLeading();
        }
        if (!text.isBlank()) chunks.add(text);
        return chunks;
    }

    static void log(String msg) {
        System.out.println("[" + pluginId.toUpperCase() + "] " + msg);
    }

    static final List<String> beforeConnect = new CopyOnWriteArrayList<>();
    static volatile boolean   onBus;

    /**
     * A problem not resolved here: Log.error, which the kernel reports as system.error — the other
     * channels show it to the owner and the heartbeat hands it to the steward (Boot also shows it
     * at start). Before the connection exists it is kept and reported once connected.
     */
    static void error(String msg) {
        if (onBus) { Log.error(msg); return; }
        System.out.println("[" + pluginId.toUpperCase() + "] ERROR: " + msg);
        beforeConnect.add(msg);
    }

    static void connected(OutputStream out) {
        Log.configure(pluginId.toUpperCase(), out);
        onBus = true;
        beforeConnect.forEach(m -> Log.error(m));
        beforeConnect.clear();
    }
}
