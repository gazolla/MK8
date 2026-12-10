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
//SOURCES ../../helpers/KernelClient.java
//SOURCES ../../helpers/ChatRender.java
//SOURCES TelegramRichText.java

import com.fasterxml.jackson.databind.JsonNode;
import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.model.BotCommand;
import com.pengrad.telegrambot.model.LinkPreviewOptions;
import com.pengrad.telegrambot.model.Message;
import com.pengrad.telegrambot.model.Update;
import com.pengrad.telegrambot.model.reaction.ReactionTypeEmoji;
import com.pengrad.telegrambot.model.request.ChatAction;
import com.pengrad.telegrambot.model.request.ParseMode;
import com.pengrad.telegrambot.model.request.ReplyParameters;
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
    static final Map<Long, Integer>    lastUserMsgId = new ConcurrentHashMap<>(); // chatId → latest user messageId

    static final LinkPreviewOptions NO_PREVIEW = new LinkPreviewOptions().isDisabled(true);
    static final LinkPreviewOptions COMPACT_PREVIEW = new LinkPreviewOptions().preferSmallMedia(true);

    static final Map<String, String> EFFECT_IDS = Map.ofEntries(
            Map.entry("confetti", "5104841245755180586"),
            Map.entry("party", "5104841245755180586"),
            Map.entry("🎉", "5104841245755180586"),
            Map.entry("fire", "5046509860389126442"),
            Map.entry("🔥", "5046509860389126442"),
            Map.entry("heart", "5159385139981059251"),
            Map.entry("❤️", "5159385139981059251"),
            Map.entry("thumbs_up", "5107584321108051014"),
            Map.entry("thumbsup", "5107584321108051014"),
            Map.entry("👍", "5107584321108051014"),
            Map.entry("thumbs_down", "5104858069142078462"),
            Map.entry("👎", "5104858069142078462"),
            Map.entry("poop", "5046589136895476101"),
            Map.entry("💩", "5046589136895476101")
    );

    record SendOptions(String effect, boolean silent, boolean protect, Integer replyToMsgId) {
        static final SendOptions DEFAULT = new SendOptions(null, false, false, null);
    }

    static volatile TelegramBot  bot;
    static volatile String       pluginId = "telegram";
    static volatile OutputStream globalOut;
    static volatile Channel      channel;
    static volatile Map<String, String> customEmojis = Map.of();
    static volatile boolean      effectsEnabled = !"false".equalsIgnoreCase(System.getenv("MK8_TELEGRAM_EFFECTS"));
    static final ThreadLocal<SendOptions> pendingSendOpts = new ThreadLocal<>();
    static final AtomicBoolean   polling = new AtomicBoolean(false);

    record TypingLoop(Thread thread, AtomicBoolean cancelled) {
        void stop() { cancelled.set(true); thread.interrupt(); }
    }

    /** How Telegram shows things; conversations are chat ids. */
    static final Channel.Surface SURFACE = new Channel.Surface() {
        @Override public void text(String c, String text) {
            SendOptions opts = pendingSendOpts.get();
            sendMessage(Long.parseLong(c), text, opts != null ? opts : SendOptions.DEFAULT);
        }
        @Override public void thinking(String c, String status) {
            long chatId = Long.parseLong(c);
            stopTypingLoop(chatId);
            String html = toThinkingHtml(status);
            Integer msgId = thinkingMsg.get(chatId);       // one status line per request: edit it in place
            if (msgId != null) {
                var edit = bot.execute(new EditMessageText(chatId, msgId, html)
                        .parseMode(ParseMode.HTML)
                        .linkPreviewOptions(NO_PREVIEW));
                if (edit.isOk() || String.valueOf(edit.description()).contains("not modified")) return;
                var plainEdit = bot.execute(new EditMessageText(chatId, msgId, status));
                if (plainEdit.isOk() || String.valueOf(plainEdit.description()).contains("not modified")) return;
            }
            var resp = bot.execute(new SendMessage(chatId, html)
                    .parseMode(ParseMode.HTML)
                    .linkPreviewOptions(NO_PREVIEW)
                    .disableNotification(true));
            if (!resp.isOk()) resp = bot.execute(new SendMessage(chatId, status).disableNotification(true));
            if (resp.isOk()) thinkingMsg.put(chatId, resp.message().messageId());
        }
        @Override public void response(String c, String text) {
            long chatId = Long.parseLong(c);
            Integer userMsgId = lastUserMsgId.remove(chatId);
            Integer msgId = thinkingMsg.remove(chatId);
            String effectId = inferEffectId(text, chatId);
            SendOptions opts = new SendOptions(effectId, false, false, chatId < 0 ? userMsgId : null);

            if (msgId != null && effectId != null) {
                // Message effects only play on SendMessage (EditMessageText cannot attach messageEffectId).
                try { bot.execute(new DeleteMessage(chatId, msgId)); } catch (Exception ignored) {}
                sendMessage(chatId, text, opts);
            } else if (msgId != null) {
                editThinkingIntoResponse(chatId, msgId, text, opts);
            } else {
                sendMessage(chatId, text, opts);
            }
            if (userMsgId != null) reactAsync(chatId, userMsgId, "👍");
        }
        @Override public void typing(String c, String chunk) {
            long chatId = Long.parseLong(c);
            if (!thinkingMsg.containsKey(chatId)) startTypingLoop(chatId);
        }
        @Override public void file(String c, Path f) { sendFile(Long.parseLong(c), f); }
        @Override public void voice(String c, Path audio) {
            long chatId = Long.parseLong(c);
            Integer userMsgId = lastUserMsgId.remove(chatId);
            Integer msgId = thinkingMsg.remove(chatId);
            if (msgId != null) {
                try { bot.execute(new DeleteMessage(chatId, msgId)); } catch (Exception ignored) {}
            }
            try { bot.execute(new SendChatAction(chatId, ChatAction.upload_voice)); } catch (Exception ignored) {}
            var resp = bot.execute(new SendVoice(chatId, audio.toFile()));
            if (resp.isOk()) log("sendVoice OK: " + audio.getFileName());
            else { log("sendVoice failed (" + resp.errorCode() + " " + resp.description() + "), sending as a file"); sendFile(chatId, audio); }
            if (userMsgId != null) reactAsync(chatId, userMsgId, "👍");
        }
        @Override public void redact(String c, Object ref) {
            if (ref instanceof Integer id) try { bot.execute(new DeleteMessage(Long.parseLong(c), id)); } catch (Exception ignored) {}
        }
        @Override public void idle(String c) { stopTypingLoop(Long.parseLong(c)); }
    };

    // ── Main ──────────────────────────────────────────────────────────────────

    public static void main(String[] args) throws Exception {
        var cfg = PluginConfig.load("plugin.json");
        pluginId = cfg.id();
        loadVisualConfig(cfg.raw());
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
                .restrictFilesTo(Workspace.ROOT)
                .renderWith(ChatRender.viaTool(Workspace.ROOT))    // a chart, diagram or report arrives as PNG/PDF
                .transcribeWith(ChatRender.transcribeViaTool(Workspace.ROOT))    // a voice message arrives as text
                .speakWith(ChatRender.speakViaTool(Workspace.ROOT));             // and is answered by voice too

        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, TelegramPlugin::handle, TelegramPlugin::connected);
    }

    /** getMe: false only when Telegram refuses the token (401/404); a network error is left to the poll loop. */
    static boolean tokenAccepted() {
        try {
            GetMeResponse me = bot.execute(new GetMe());
            if (me.isOk()) {
                log("Bot @" + me.user().username() + " accepted the token.");
                registerCommandsAsync();
                return true;
            }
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

    static final int TRANSIENT_POLL_ERRORS_BEFORE_ALERT = 3;

    /**
     * Escalates a non-fatal polling failure to ERROR (which wakes Triage) only after
     * {@link #TRANSIENT_POLL_ERRORS_BEFORE_ALERT} consecutive failed polls, so an isolated
     * 502/timeout recovers quietly on the next 3 s retry.
     */
    static boolean shouldAlertPollError(int consecutiveProblems, String problem, String lastProblem) {
        if (consecutiveProblems == TRANSIENT_POLL_ERRORS_BEFORE_ALERT) return true;
        return consecutiveProblems > TRANSIENT_POLL_ERRORS_BEFORE_ALERT && !problem.equals(lastProblem);
    }

    static void pollLoop(OutputStream out) {
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        int[] offset = {0};
        String lastProblem = null;                       // log a problem when it starts, not on every retry
        int consecutiveProblems = 0;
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
                            inOrder(chatOf(upd), () -> handleUpdate(upd), executor);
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
                consecutiveProblems = 0;
            } else {
                consecutiveProblems++;
                if (shouldAlertPollError(consecutiveProblems, problem, lastProblem)) error(problem);
                else if (!problem.equals(lastProblem)) log("Transient poll issue (" + consecutiveProblems + "/" + TRANSIENT_POLL_ERRORS_BEFORE_ALERT + "): " + problem);
                try { Thread.sleep(3_000); } catch (InterruptedException ie) { break; }
            }
            lastProblem = problem;
        }
    }

    /** The open tail of each chat's update queue; removed once the chat goes idle. */
    static final Map<Long, java.util.concurrent.CompletableFuture<Void>> chatQueues = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Updates of one chat are handled one after another, in the order Telegram sent them; other
     * chats at once. With a thread per update, two messages sent back to back could reach the bus
     * inverted (docs/concorrencia.md, L2/C3); the agent keeps the order from there on.
     */
    static void inOrder(Long chat, Runnable task, java.util.concurrent.Executor executor) {
        if (chat == null) { executor.execute(task); return; }
        var mine = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
        chatQueues.compute(chat, (k, prev) -> {
            var next = (prev == null ? java.util.concurrent.CompletableFuture.<Void>completedFuture(null) : prev)
                    .thenRunAsync(task, executor);
            mine.set(next);
            return next;
        });
        mine.get().whenComplete((r, e) -> chatQueues.remove(chat, mine.get()));
    }

    static Long chatOf(Update u) {
        return u.message() != null && u.message().chat() != null ? u.message().chat().id() : null;
    }

    static void handleUpdate(Update update) {
        try {
            Message msg = update.message();
            if (msg == null) return;
            if (msg.text() == null) {
                if (msg.voice() != null || msg.audio() != null) handleVoice(msg);
                return;
            }
            long chatId = msg.chat().id();
            long userId = msg.from() != null ? msg.from().id() : chatId;
            String text = msg.text().trim();
            if (!text.startsWith("/") && channel.allowed(String.valueOf(userId))) {
                lastUserMsgId.put(chatId, msg.messageId());
                reactAsync(chatId, msg.messageId(), "👀");
                startTypingLoop(chatId);
            }
            channel.inbound(String.valueOf(chatId), String.valueOf(userId), text, msg.messageId());
            log("→ inbound chatId=" + chatId);
        } catch (Exception e) {
            log("handleUpdate error: " + e.getMessage());
        }
    }

    /** Bots download files of at most 20 MB (getFile). */
    static final long MAX_DOWNLOAD = 20L * 1024 * 1024;

    /**
     * A voice note or an audio file: the channel transcribes it (helpers/Channel.java, Voice) and it
     * goes on as if typed. The audio is downloaded only for an allowed user, under .chat/voice/.
     */
    static void handleVoice(Message msg) {
        long chatId = msg.chat().id();
        long userId = msg.from() != null ? msg.from().id() : chatId;
        String fileId   = msg.voice() != null ? msg.voice().fileId()   : msg.audio().fileId();
        Integer seconds = msg.voice() != null ? msg.voice().duration() : msg.audio().duration();
        Long size       = msg.voice() != null ? msg.voice().fileSize() : msg.audio().fileSize();
        boolean allowed = channel.allowed(String.valueOf(userId));
        if (allowed) {
            lastUserMsgId.put(chatId, msg.messageId());
            reactAsync(chatId, msg.messageId(), "👀");
            startTypingLoop(chatId);
        }
        // The language of the user's Telegram app ("pt-br"): what the transcription and the spoken answer use.
        String language = msg.from() != null && msg.from().languageCode() != null ? msg.from().languageCode() : "";
        channel.voice(String.valueOf(chatId), String.valueOf(userId), language, seconds == null ? 0 : seconds, () -> {
            if (size != null && size > MAX_DOWNLOAD)
                throw new IllegalStateException("arquivo de " + size / (1024 * 1024) + " MB; o Telegram só entrega até 20 MB a bots");
            var got = bot.execute(new GetFile(fileId));
            if (!got.isOk() || got.file() == null) throw new IllegalStateException("o Telegram não entregou o arquivo: " + got.description());
            String path = String.valueOf(got.file().filePath());
            String ext = path.contains(".") ? path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "ogg";
            Path dir = Workspace.ROOT.resolve(ChatRender.VOICE_DIR);
            Files.createDirectories(dir);
            Path f = dir.resolve(chatId + "-" + msg.messageId() + "." + ext);
            Files.write(f, bot.getFileContent(got.file()));
            return f;
        });
        log("→ voice chatId=" + chatId + " " + seconds + " s");
    }

    // ── system.telegram.send capability ───────────────────────────────────────

    static void handleTelegramSend(KernelEvent event, OutputStream out) {
        try {
            JsonNode input = KernelEvent.MAPPER.readTree(event.payload());
            if (input.has("input")) input = input.get("input");
            String effect = resolveEffectId(input.path("effect").asText(""));
            boolean silent = input.path("silent").asBoolean(false);
            boolean protect = input.path("protect").asBoolean(false);
            pendingSendOpts.set(new SendOptions(effect, silent, protect, null));
            String result;
            try {
                result = channel.send(input.path("message").asText(""), input.path("sessionId").asText(null));
            } finally {
                pendingSendOpts.remove();
            }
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
        String fname = file.getFileName().toString();
        String name = fname.toLowerCase(Locale.ROOT);
        boolean tryPhoto = name.endsWith(".jpg") || name.endsWith(".jpeg")
                        || name.endsWith(".png") || name.endsWith(".gif") || name.endsWith(".webp");
        String caption = "📎 <b>" + TelegramRichText.escapeHtml(fname) + "</b>";
        java.io.File f = file.toFile();
        if (tryPhoto) {
            try { bot.execute(new SendChatAction(chatId, ChatAction.upload_photo)); } catch (Exception ignored) {}
            var resp = bot.execute(new SendPhoto(chatId, f).caption(caption).parseMode(ParseMode.HTML));
            if (resp.isOk()) { log("sendFile OK (photo): " + fname); return; }
            log("sendFile photo failed (" + resp.errorCode() + "), falling back to document");
        }
        if (name.endsWith(".mp3") || name.endsWith(".m4a") || name.endsWith(".ogg") || name.endsWith(".oga")) {
            var resp = bot.execute(new SendAudio(chatId, f).caption(caption).parseMode(ParseMode.HTML));
            if (resp.isOk()) { log("sendFile OK (audio): " + fname); return; }
            log("sendFile audio failed (" + resp.errorCode() + "), falling back to document");
        }
        try { bot.execute(new SendChatAction(chatId, ChatAction.upload_document)); } catch (Exception ignored) {}
        var resp = bot.execute(new SendDocument(chatId, f).caption(caption).parseMode(ParseMode.HTML));
        if (resp.isOk()) log("sendFile OK (document): " + fname);
        else log("sendFile FAILED: " + resp.errorCode() + " — " + resp.description());
    }

    // ── Rich Text, Visual Effects & Reactions ─────────────────────────────────

    static void sendMessage(long chatId, String text) {
        sendMessage(chatId, text, SendOptions.DEFAULT);
    }

    static void sendMessage(long chatId, String text, SendOptions opts) {
        if (text == null || text.isBlank()) return;
        String html = TelegramRichText.toHtml(text, customEmojis);
        List<String> htmlChunks = TelegramRichText.splitHtml(html, 3850);
        List<String> plainChunks = splitMessage(text, 4000);
        String effectId = opts.effect() != null ? opts.effect() : inferEffectId(text, chatId);
        sendHtmlChunks(chatId, htmlChunks, plainChunks, opts, effectId, false);
    }

    private static void editThinkingIntoResponse(long chatId, int msgId, String text, SendOptions opts) {
        String html = TelegramRichText.toHtml(text, customEmojis);
        List<String> htmlChunks = TelegramRichText.splitHtml(html, 3850);
        if (!htmlChunks.isEmpty()) {
            var edit = bot.execute(new EditMessageText(chatId, msgId, htmlChunks.get(0))
                    .parseMode(ParseMode.HTML)
                    .linkPreviewOptions(COMPACT_PREVIEW));
            if (edit.isOk() || String.valueOf(edit.description()).contains("not modified")) {
                if (htmlChunks.size() > 1) {
                    List<String> restHtml = htmlChunks.subList(1, htmlChunks.size());
                    sendHtmlChunks(chatId, restHtml, List.of(), opts, null, true);
                }
                return;
            }
        }
        List<String> plainChunks = splitMessage(text, 4000);
        if (!plainChunks.isEmpty() && bot.execute(new EditMessageText(chatId, msgId, plainChunks.get(0))).isOk()) {
            for (int i = 1; i < plainChunks.size(); i++) {
                bot.execute(new SendMessage(chatId, plainChunks.get(i)));
            }
            return;
        }
        sendMessage(chatId, text, opts);
    }

    private static void sendHtmlChunks(long chatId, List<String> htmlChunks, List<String> plainFallback,
                                       SendOptions opts, String firstChunkEffectId, boolean silentFollowUp) {
        for (int i = 0; i < htmlChunks.size(); i++) {
            String chunk = htmlChunks.get(i);
            SendMessage req = new SendMessage(chatId, chunk)
                    .parseMode(ParseMode.HTML)
                    .linkPreviewOptions(looksLikeNotice(chunk) ? NO_PREVIEW : COMPACT_PREVIEW);
            if (opts.silent() || silentFollowUp || i > 0) req.disableNotification(true);
            if (opts.protect()) req.protectContent(true);
            if (i == 0 && opts.replyToMsgId() != null) {
                req.replyParameters(new ReplyParameters(opts.replyToMsgId()).allowSendingWithoutReply(true));
            }
            if (i == 0 && firstChunkEffectId != null && chatId > 0) {
                req.messageEffectId(firstChunkEffectId);
            }

            var resp = bot.execute(req);
            if (!resp.isOk() && i == 0 && firstChunkEffectId != null && chatId > 0) {
                // Retry without effect in case client/API refuses effect id
                req = new SendMessage(chatId, chunk)
                        .parseMode(ParseMode.HTML)
                        .linkPreviewOptions(looksLikeNotice(chunk) ? NO_PREVIEW : COMPACT_PREVIEW);
                if (opts.silent() || silentFollowUp) req.disableNotification(true);
                if (opts.protect()) req.protectContent(true);
                resp = bot.execute(req);
            }
            if (!resp.isOk()) {
                String fallback = i < plainFallback.size() ? plainFallback.get(i) : stripTags(chunk);
                var plainResp = bot.execute(new SendMessage(chatId, fallback));
                if (!plainResp.isOk()) {
                    Log.warn("reply to chat " + chatId + " not delivered: "
                            + plainResp.errorCode() + " " + plainResp.description());
                }
            }
        }
    }

    static String toThinkingHtml(String status) {
        if (status == null || status.isBlank()) return "⏳ <i>Thinking...</i>";
        String clean = status.strip();
        if (clean.startsWith("⏳")) {
            String rest = clean.substring(clean.offsetByCodePoints(0, 1)).stripLeading();
            return "⏳ <i>" + TelegramRichText.escapeHtml(rest) + "</i>";
        }
        return TelegramRichText.toHtml(clean, customEmojis);
    }

    static boolean looksLikeNotice(String htmlChunk) {
        return htmlChunk.startsWith("⚠️") || htmlChunk.startsWith("🔔")
                || htmlChunk.startsWith("🔐") || htmlChunk.startsWith("✅");
    }

    static String resolveEffectId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String key = raw.strip().toLowerCase(Locale.ROOT);
        if (EFFECT_IDS.containsKey(key)) return EFFECT_IDS.get(key);
        return key.matches("\\d{5,30}") ? key : null;
    }

    static String inferEffectId(String text, long chatId) {
        if (!effectsEnabled || chatId <= 0 || text == null || text.isBlank()) return null;
        String trimmed = text.stripLeading();
        if (trimmed.startsWith("🎉")) return EFFECT_IDS.get("confetti");
        if (trimmed.startsWith("🔥")) return EFFECT_IDS.get("fire");
        if (trimmed.startsWith("❤️")) return EFFECT_IDS.get("heart");
        if (trimmed.startsWith("✅")) return EFFECT_IDS.get("thumbs_up");
        return null;
    }

    static void reactAsync(long chatId, int messageId, String emoji) {
        if (bot == null || messageId <= 0 || emoji == null || emoji.isBlank()) return;
        Thread.ofVirtual().start(() -> {
            try {
                bot.execute(new SetMessageReaction(chatId, messageId, new ReactionTypeEmoji(emoji)));
            } catch (Exception ignored) {}
        });
    }

    static void registerCommandsAsync() {
        if (bot == null) return;
        Thread.ofVirtual().start(() -> {
            try {
                bot.execute(new SetMyCommands(
                        new BotCommand("help", "Mostrar ajuda e comandos disponíveis"),
                        new BotCommand("reset", "Iniciar uma nova sessão limpa"),
                        new BotCommand("cancel", "Cancelar ação ou captura atual")
                ));
            } catch (Exception ignored) {}
        });
    }

    static void loadVisualConfig(JsonNode raw) {
        if (raw == null) return;
        if (raw.has("effectsEnabled")) effectsEnabled = raw.path("effectsEnabled").asBoolean(true);
        JsonNode mapNode = raw.path("customEmojis");
        if (mapNode.isObject() && !mapNode.isEmpty()) {
            Map<String, String> loaded = new LinkedHashMap<>();
            mapNode.fields().forEachRemaining(e -> {
                String id = e.getValue().asText("").strip();
                if (!e.getKey().isBlank() && id.matches("\\d{5,30}")) loaded.put(e.getKey(), id);
            });
            customEmojis = Collections.unmodifiableMap(loaded);
        }
    }

    private static String stripTags(String html) {
        return html.replaceAll("<[^>]+>", "")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&amp;", "&");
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
