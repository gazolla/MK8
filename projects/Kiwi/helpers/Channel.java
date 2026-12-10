// Shared helper — included via //SOURCES by Kiwi channel plugins (telegram, console, …).
// No JBang header (not an entry point). Depends only on KernelEvent + PluginBase
// (provided by the including plugin's //SOURCES).
//
// The channel contract. A channel is a plugin that connects the owner's conversations somewhere
// (a chat app, a terminal) to the bus; it implements only a Surface (how to show things there) and
// feeds what the user types to inbound(...). Everything else is the same for every channel and
// lives here, so a new channel (WhatsApp, Discord, …) never re-implements it:
//
//   Sessions   each conversation has a stable sessionId "<prefix>-<conversation>" ("-<random>"
//              after /reset); the prefix is the channel id unless the channel keeps an older one. A channel shows only events of its own sessions.
//   Inbound    chat.prompt {text}, sessionId = the conversation's session, source = the channel.
//              Deny-by-default: only allowed users reach the bus (<CHANNEL>_ALLOWED_USERS,
//              comma-separated; "*" opens it). Built-in commands: /help, /reset (new session),
//              /cancel; any other "/…" goes to the assistant as text.
//   Voice      voice(conversation, user, language, seconds, download): a voice/audio message
//              (≤ 10 min) is downloaded, transcribed by the channel's Transcriber in the user's
//              language (transcribeWith; Telegram uses tool.audio.transcribe), echoed as "🎤 <text>"
//              and prompted like typed text; the audio is deleted after. No model sees the audio; a
//              secret is never taken by voice. While the user talks by voice, each answer also comes
//              spoken (speakWith; Surface.voice) — typed text switches back to text only.
//   Outbound   chat.thinking {status}, chat.typing {text}, chat.response {response} for its sessions;
//              workspace.file.updated {path} files announced during a request are sent together
//              with its chat.response (a background notice — "segundo plano" — keeps them for the
//              final answer). A channel given a Renderer (renderWith) sends a drawing (.svg .mmd
//              .vl.json) as its PNG and a document (.md .html) as its PDF plus the original.
//   Secrets    secret.elicit {sessionId, key, prompt} for one of its sessions: the user's next
//              message goes straight to the vault (secret.set), never to the model; the channel may
//              erase it (Surface.redact); then the assistant is nudged to retry.
//   Owner      owner.notify {text, icon?} (e.g. a pending approval): shown in every owner conversation —
//              the allowed users' private conversations plus those seen since start — as
//              "<icon> text" (icon 🔔 by default; "" for a text that brings its own).
//              system.error {source, message} (a problem nobody resolved, reported by the kernel):
//              shown the same way, as "⚠️ source: message" — except one this channel itself raised,
//              and, while the triage is alive (triage.alive), any but the triage's own: the triage
//              turns it into a numbered incident note.
//   Send       system.<channel>.send {message, sessionId?}: to one conversation, or to every owner
//              conversation. sessionId may also name an owner conversation directly ("123456789") or
//              a session of it that no longer lives (after a restart or /reset), so a routine's
//              saved target keeps working.
//
// Approvals need no channel code: the owner answers in any channel's conversation and the
// assistant records the decision; every channel inherits the same gate.

import com.fasterxml.jackson.databind.JsonNode;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public final class Channel {

    /** What a concrete channel knows how to do in one of its conversations. */
    public interface Surface {
        void text(String conversation, String text);
        /** A status line while the request runs (Telegram keeps it to edit it into the answer). */
        default void thinking(String conversation, String status) { text(conversation, status); }
        /** The answer to the request. */
        default void response(String conversation, String text) { text(conversation, text); }
        /** Activity: a streamed chunk or just "typing…"; ignored by default. */
        default void typing(String conversation, String chunk) {}
        /** A file produced for the conversation. */
        default void file(String conversation, Path file) { text(conversation, "📎 " + file.getFileName() + " — " + file); }
        /** Erase the message that carried a captured secret (ref = what inbound was given). */
        default void redact(String conversation, Object ref) {}
        /** An answer spoken (an audio file); by default sent as a file. */
        default void voice(String conversation, Path audio) { file(conversation, audio); }
        /** The request is over (stop typing indicators and the like). */
        default void idle(String conversation) {}
    }

    public static final String SECRET_NUDGE =
            "O segredo solicitado foi configurado com sucesso. Execute novamente a ação que o solicitou.";
    static final String BACKGROUND_MARK = "segundo plano";

    public final String id;
    final String prefix;
    final Surface surface;
    final Set<String> allowedUsers;
    final boolean allowAll;
    final Supplier<OutputStream> bus;

    record PendingSecret(String key, String prompt) {}

    final Map<String, String> sessionOf      = new ConcurrentHashMap<>();   // conversation → session
    final Map<String, String> conversationOf = new ConcurrentHashMap<>();   // session → conversation
    final Map<String, Set<Path>> pendingFiles = new ConcurrentHashMap<>();  // conversation → files
    final Map<String, Deque<PendingSecret>> awaitingSecret = new ConcurrentHashMap<>(); // conversation → FIFO queue
    volatile Path allowedFileRoot = null;
    static final String TRIAGE = "triage", TRIAGE_ALIVE = "triage.alive";
    /** Until when the triage counts as alive (its last triage.alive + 2.5 intervals). */
    volatile long triageUntil = 0;
    volatile java.util.function.Predicate<String> privateConversationFilter = c -> c != null && !c.startsWith("-");

    /** Configures which conversation ids count as private owner DMs (excluded: group chats starting with '-'). */
    public Channel privateConversations(java.util.function.Predicate<String> filter) {
        if (filter != null) this.privateConversationFilter = filter;
        return this;
    }

    /**
     * Turns a file the chat cannot show as it is into one it can (e.g. tool.render: a chart's SVG or
     * Vega-Lite → PNG, a Markdown report → PDF); null when it could not.
     */
    public interface Renderer { Path render(Path source, String format); }

    volatile Renderer renderer = null;

    /**
     * A channel whose chat shows images and PDFs but not their source sends, for a file of
     * {@link #renderedAs}, the rendered one instead: a drawing only as its PNG, a document as its PDF
     * plus the original (the editable one). A file already rendered in the same answer is not
     * rendered again; a render that fails sends the original, as before.
     */
    public Channel renderWith(Renderer r) {
        this.renderer = r;
        return this;
    }

    /** What a chat shows instead of a file: "png" (a drawing), "pdf" (a document), null (as it is). */
    public static String renderedAs(String fileName) {
        String n = fileName.toLowerCase(Locale.ROOT);
        if (n.endsWith(".svg") || n.endsWith(".mmd") || n.endsWith(".mermaid") || n.endsWith(".vl.json")) return "png";
        if (n.endsWith(".md") || n.endsWith(".markdown") || n.endsWith(".html") || n.endsWith(".htm")) return "pdf";
        return null;
    }

    /** The file name without its extension (".vl.json" counts as one). */
    public static String baseName(String fileName) {
        String n = fileName.toLowerCase(Locale.ROOT).endsWith(".vl.json") ? fileName.substring(0, fileName.length() - 8) : fileName;
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** Sends the files of one answer, rendered where the chat needs it. */
    void deliver(String c, Collection<Path> files) {
        List<Path> all = new ArrayList<>(files);
        for (Path f : all) {
            if (f.getFileName().toString().startsWith(".") || !Files.isRegularFile(f)) continue;
            String format = renderer == null ? null : renderedAs(f.getFileName().toString());
            if (format == null) { surface.file(c, f); continue; }
            if (alreadyRendered(all, f, format)) {                    // its PNG/PDF is in this answer too
                if (format.equals("pdf")) surface.file(c, f);          // a document's original still goes
                continue;
            }
            Path shown = null;
            try { shown = renderer.render(f, format); } catch (Exception e) {
                System.err.println("[CHANNEL] render of " + f.getFileName() + " failed: " + e.getMessage());
            }
            if (shown != null && Files.isRegularFile(shown)) surface.file(c, shown);
            if (shown == null || format.equals("pdf")) surface.file(c, f);
        }
    }

    /** The answer already carries this file rendered (same folder and name, the format's extension). */
    static boolean alreadyRendered(List<Path> files, Path f, String format) {
        String want = baseName(f.getFileName().toString()) + "." + format;
        for (Path o : files)
            if (o != f && Objects.equals(o.getParent(), f.getParent()) && o.getFileName().toString().equalsIgnoreCase(want)) return true;
        return false;
    }

    /** Restricts workspace.file.updated deliveries strictly inside {@code root}. */
    public Channel restrictFilesTo(Path root) {
        this.allowedFileRoot = root;
        return this;
    }

    /** Validates and canonicalizes a file path received from workspace.file.updated. */
    Path safeWorkspaceFile(String raw) {
        if (raw == null || raw.isBlank() || raw.indexOf('\0') >= 0) return null;
        try {
            Path parsed = Path.of(raw);
            for (Path seg : parsed) {
                String s = seg.toString().toLowerCase(Locale.ROOT);
                // equipe/ is the team's own notebook (lessons learned): written in the owner's
                // session by colleagues, never a delivery to the owner.
                if ("..".equals(s) || "mind".equals(s) || "data".equals(s) || "logs".equals(s)
                        || "scratch".equals(s) || "equipe".equals(s) || ".git".equals(s) || s.startsWith(".env")) {
                    return null;
                }
            }
            if (Files.isSymbolicLink(parsed)) return null;
            String fname = parsed.getFileName() != null ? parsed.getFileName().toString().toLowerCase(Locale.ROOT) : "";
            if (fname.endsWith(".key") || fname.endsWith(".db") || fname.endsWith(".sqlite") || fname.endsWith(".pem")) {
                return null;
            }
            Path root = allowedFileRoot;
            if (root != null) {
                String rel = raw.replace('\\', '/');
                if (!parsed.isAbsolute() && rel.startsWith("workspace/")) rel = rel.substring("workspace/".length());
                return SafePath.resolveWithin(root, rel);
            }
            return parsed.normalize();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * @param allowed the allow-list value (e.g. the TELEGRAM_ALLOWED_USERS env): comma-separated
     *                user ids, "*" for anyone, null/blank for nobody.
     */
    public Channel(String id, String allowed, Surface surface, Supplier<OutputStream> bus) {
        this(id, id, allowed, surface, bus);
    }

    /** @param prefix the session prefix (e.g. "tg" so existing Telegram conversations keep their history). */
    public Channel(String id, String prefix, String allowed, Surface surface, Supplier<OutputStream> bus) {
        this.id = id;
        this.prefix = prefix;
        this.surface = surface;
        this.bus = bus;
        this.allowAll = allowed != null && allowed.trim().equals("*");
        Set<String> users = new LinkedHashSet<>();
        if (allowed != null && !allowAll)
            for (String u : allowed.split(",")) if (!u.isBlank()) users.add(u.trim());
        this.allowedUsers = Collections.unmodifiableSet(users);
    }

    /** The allow-list variable for a channel id: telegram → TELEGRAM_ALLOWED_USERS. */
    public static String allowListEnv(String channelId) {
        return channelId.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_") + "_ALLOWED_USERS";
    }

    public boolean allowed(String user) { return allowAll || allowedUsers.contains(user); }

    public String session(String conversation) {
        return sessionOf.computeIfAbsent(conversation, c -> {
            String s = prefix + "-" + c;
            conversationOf.put(s, c);
            return s;
        });
    }

    public String conversation(String sessionId) { return sessionId == null ? null : conversationOf.get(sessionId); }

    // ── User → bus ────────────────────────────────────────────────────────────

    /**
     * What the user typed in a conversation. {@code ref} identifies the message for
     * {@link Surface#redact} (e.g. a Telegram message id); may be null.
     */
    public void inbound(String conversation, String user, String text, Object ref) {
        if (text == null) return;
        text = text.strip();
        if (!allowed(user)) { deny(conversation, user); return; }
        PendingSecret current = null, next = null;
        boolean cancelled = false;
        synchronized (awaitingSecret) {
            Deque<PendingSecret> q = awaitingSecret.get(conversation);
            if (q != null && !q.isEmpty()) {
                if (text.equalsIgnoreCase("/cancel")) {
                    awaitingSecret.remove(conversation);
                    cancelled = true;
                } else {
                    current = q.pollFirst();
                    next = q.peekFirst();
                    if (q.isEmpty()) awaitingSecret.remove(conversation);
                }
            }
        }
        if (cancelled) { surface.text(conversation, "Captura de segredo cancelada."); return; }
        if (current != null) {
            invoke("secret.set", Map.of("key", current.key(), "value", text));
            surface.redact(conversation, ref);
            surface.text(conversation, "✅ Segredo `" + current.key() + "` salvo com segurança.");
            if (next != null) promptSecret(conversation, next);
            else prompt(conversation, SECRET_NUDGE);
            return;
        }
        if (text.isEmpty()) return;
        voiceMode.remove(conversation);
        String cmd = text.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        switch (cmd) {
            case "/help", "/start" -> surface.text(conversation, "Kiwi — send any message to talk to the assistant.\n"
                    + "Files produced for you are sent here with the answer.\n\n"
                    + "/reset — start a new conversation\n/cancel — cancel a pending secret capture\n/help — this message");
            case "/reset" -> {
                String old = sessionOf.remove(conversation);
                if (old != null) conversationOf.remove(old);
                String s = prefix + "-" + conversation + "-" + UUID.randomUUID().toString().substring(0, 8);
                sessionOf.put(conversation, s);
                conversationOf.put(s, conversation);
                pendingFiles.remove(conversation);
                surface.idle(conversation);
                surface.text(conversation, "New session started.");
            }
            case "/cancel" -> surface.text(conversation, "Nothing to cancel.");
            default -> prompt(conversation, text);
        }
    }

    // ── Voice ─────────────────────────────────────────────────────────────────

    /** Speech to text (e.g. tool.audio.transcribe): a recorded file → what was said; language may be "". */
    public interface Transcriber { String transcribe(Path audio, String language) throws Exception; }

    /** Text to speech (e.g. tool.audio.speak): what to say → an audio file the surface can send as voice. */
    public interface Speaker { Path speak(String text, String language) throws Exception; }

    /** Fetches a voice message's audio to a local file (the channel's download). */
    public interface Download { Path fetch() throws Exception; }

    /** The longest voice message transcribed (10 minutes). */
    public static final int MAX_VOICE_SECONDS = 600;

    volatile Transcriber transcriber = null;
    volatile Speaker speaker = null;
    /** Conversations whose user last spoke by voice → their language: the answers go spoken too. */
    final Map<String, String> voiceMode = new ConcurrentHashMap<>();

    /** A channel that can send voice answers them by voice while the user talks by voice. */
    public Channel speakWith(Speaker s) {
        this.speaker = s;
        return this;
    }

    /** A channel that receives voice messages turns them into text with {@code t}. */
    public Channel transcribeWith(Transcriber t) {
        this.transcriber = t;
        return this;
    }

    /**
     * A voice or audio message: downloaded, transcribed, echoed ("🎤 …") and sent as the user's
     * prompt — the same as typed text, but never a command and never a secret. The audio file is
     * deleted once read. Same allow-list as {@link #inbound}.
     */
    public void voice(String conversation, String user, String language, int seconds, Download download) {
        if (!allowed(user)) { deny(conversation, user); return; }
        if (hasPendingSecret(conversation)) {
            surface.text(conversation, "🔐 Envie o segredo como texto (ou /cancel); áudio não é aceito para segredos.");
            return;
        }
        String said = null, problem = null;
        if (transcriber == null) problem = "mensagens de voz não estão disponíveis aqui; escreva o texto.";
        else if (seconds > MAX_VOICE_SECONDS) problem = "o áudio tem " + seconds / 60 + " min; o limite é "
                + MAX_VOICE_SECONDS / 60 + " min. Envie um mais curto ou escreva o texto.";
        else {
            Path audio = null;
            try {
                audio = download.fetch();
                said = transcriber.transcribe(audio, language == null ? "" : language);
                if (said == null || said.isBlank()) problem = "não entendi nada no áudio; pode repetir ou escrever?";
            } catch (Exception e) {
                problem = "não consegui transcrever o áudio (" + e.getMessage() + ").";
                System.err.println("[CHANNEL] voice in " + conversation + " failed: " + e.getMessage());
            } finally {
                if (audio != null) try { Files.deleteIfExists(audio); } catch (Exception ignored) {}
            }
        }
        if (problem != null) {
            surface.idle(conversation);
            surface.text(conversation, "🎤 " + problem.substring(0, 1).toUpperCase(Locale.ROOT) + problem.substring(1));
            return;
        }
        said = said.strip();
        voiceMode.put(conversation, language == null ? "" : language);
        prompt(conversation, said);
    }

    /** The longest answer spoken; a longer one is cut at a sentence and points to the text. */
    public static final int MAX_SPOKEN_CHARS = 1200;

    /**
     * In voice mode, sends the spoken answer; also sends the written text only if the answer has
     * content that cannot be heard (links, code blocks, tables, or truncated past MAX_SPOKEN_CHARS)
     * or if speech synthesis fails.
     */
    void deliverResponse(String c, String text) {
        String language = voiceMode.get(c);
        Speaker s = speaker;
        if (language == null || s == null) {
            surface.idle(c);
            surface.response(c, text);
            return;
        }
        String said = speakable(text);
        if (said.isBlank()) {
            surface.idle(c);
            surface.response(c, text);
            return;
        }
        boolean writtenNeeded = needsWrittenCopy(text, said);
        if (writtenNeeded) {
            surface.idle(c);
            surface.response(c, text);
        }
        Thread.ofVirtual().start(() -> {
            Path audio = null;
            try {
                audio = s.speak(said, language);
                if (audio != null) {
                    if (!writtenNeeded) surface.idle(c);
                    surface.voice(c, audio);
                } else if (!writtenNeeded) {
                    surface.idle(c);
                    surface.response(c, text);
                }
            } catch (Exception e) {
                System.err.println("[CHANNEL] spoken answer in " + c + " failed: " + e.getMessage());
                if (!writtenNeeded) {
                    surface.idle(c);
                    surface.response(c, text);
                }
            } finally {
                if (audio != null) try { Files.deleteIfExists(audio); } catch (Exception ignored) {}
            }
        });
    }

    static boolean needsWrittenCopy(String markdown, String spoken) {
        if (markdown == null) return false;
        if (spoken.endsWith("O resto está na mensagem escrita.")) return true;
        return markdown.contains("```")
                || markdown.contains("http://")
                || markdown.contains("https://")
                || markdown.contains("\n|");
    }

    /**
     * An answer as it is read aloud: Markdown marks, code and links' addresses dropped (a link says
     * its text), one sentence per line; past {@link #MAX_SPOKEN_CHARS} cut at a sentence, pointing
     * to the written answer.
     */
    public static String speakable(String markdown) {
        if (markdown == null) return "";
        String t = markdown.replaceAll("(?s)```.*?```", " ")
                .replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", " ")
                .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                .replaceAll("https?://\\S+", " ")
                .replaceAll("`([^`]*)`", "$1")
                .replaceAll("(?m)^\\s{0,3}(#{1,6}|>|[-*+]|\\d+[.)])\\s+", "")
                .replaceAll("[*_~|]+", "")
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\s*\\n\\s*", "\n")
                .strip();
        if (t.length() <= MAX_SPOKEN_CHARS) return t;
        String cut = t.substring(0, MAX_SPOKEN_CHARS);
        int end = Math.max(Math.max(cut.lastIndexOf(". "), cut.lastIndexOf('\n')), Math.max(cut.lastIndexOf("! "), cut.lastIndexOf("? ")));
        return (end > MAX_SPOKEN_CHARS / 2 ? cut.substring(0, end + 1) : cut).strip() + "\nO resto está na mensagem escrita.";
    }

    void deny(String conversation, String user) {
        // Code spans keep the id and the variable name intact where messages are Markdown (Telegram).
        surface.text(conversation, "Access denied. Your user id here is `" + user + "` — add it to `"
                + allowListEnv(id) + "` to enable access.");
    }

    void prompt(String conversation, String text) {
        publish(KernelEvent.withSession("chat.prompt", json(Map.of("text", text)), id, session(conversation)));
    }

    void invoke(String capability, Map<String, ?> input) {
        publish(KernelEvent.of("capability.invoke", json(Map.of("name", capability, "input", input)), id));
    }

    // ── Bus → user ────────────────────────────────────────────────────────────

    /** Routes one bus event to the surface; true when it belonged to this channel. */
    public boolean handle(KernelEvent ev) {
        JsonNode p = tree(ev.payload());
        if ("owner.notify".equals(ev.type())) {
            String text = p.path("text").asText(""), icon = p.path("icon").asText("🔔");
            if (text.isBlank()) return false;
            ownerConversations().forEach(c -> surface.text(c, icon.isEmpty() ? text : icon + " " + text));
            return true;
        }
        if (TRIAGE_ALIVE.equals(ev.type())) {
            triageUntil = System.currentTimeMillis() + 2_500L * Math.max(5, p.path("seconds").asInt(60));
            return true;
        }
        if ("system.error".equals(ev.type())) {
            String source = p.path("source").asText("?"), message = p.path("message").asText("");
            if (message.isBlank() || source.equalsIgnoreCase(id)) return false;   // its own problem it cannot show
            // The triage numbers it and tells the owner (⚠️ #N …); only its own problems come raw.
            if (System.currentTimeMillis() < triageUntil && !source.equalsIgnoreCase(TRIAGE)) return true;
            ownerConversations().forEach(c -> surface.text(c, "⚠️ " + source + ": " + message));
            return true;
        }
        if ("secret.elicit".equals(ev.type())) {
            String c = conversation(p.path("sessionId").asText(ev.sessionId()));
            if (c == null) return false;
            if (!privateConversationFilter.test(c)) {
                surface.text(c, "🔐 O segredo só pode ser configurado em conversa privada (DM), nunca em grupo.");
                return true;
            }
            String key = p.path("key").asText("").strip();
            if (key.isEmpty()) return true;
            PendingSecret item = new PendingSecret(key, p.path("prompt").asText("Envie o segredo:"));
            boolean showNow = false;
            synchronized (awaitingSecret) {
                Deque<PendingSecret> q = awaitingSecret.computeIfAbsent(c, k -> new ArrayDeque<>());
                boolean dup = false;
                for (PendingSecret existing : q) if (existing.key().equals(key)) { dup = true; break; }
                if (!dup) {
                    showNow = q.isEmpty();
                    q.addLast(item);
                }
            }
            if (showNow) promptSecret(c, item);
            return true;
        }
        String c = conversation(ev.sessionId());
        if (c == null) return false;                                   // not our session
        switch (ev.type()) {
            case "chat.thinking" -> surface.thinking(c, p.path("status").asText("⏳ Thinking..."));
            case "chat.typing"   -> surface.typing(c, p.path("text").asText(""));
            case "chat.response" -> {
                String text = p.isObject() && p.has("response") ? p.path("response").asText("") : ev.payload();
                deliverResponse(c, text);
                if (!text.contains(BACKGROUND_MARK)) {
                    Set<Path> files = pendingFiles.remove(c);
                    if (files != null) synchronized (files) { deliver(c, files); }
                }
            }
            case "workspace.file.updated" -> {
                String path = p.path("path").asText(null);
                Path safe = safeWorkspaceFile(path);
                if (safe != null)
                    pendingFiles.computeIfAbsent(c, k -> Collections.synchronizedSet(new LinkedHashSet<>())).add(safe);
            }
            default -> { return false; }
        }
        return true;
    }

    /** Allowed users' private conversations (their id) plus every private DM conversation seen since start. */
    public Set<String> ownerConversations() {
        Set<String> all = new LinkedHashSet<>();
        for (String u : allowedUsers) if (privateConversationFilter.test(u)) all.add(u);
        for (String c : sessionOf.keySet()) if (privateConversationFilter.test(c)) all.add(c);
        return all;
    }

    /** system.<channel>.send {message, sessionId?}: to one of its sessions, or to every conversation. */
    public String send(String message, String sessionId) {
        if (message == null || message.isBlank()) throw new IllegalArgumentException("message is blank");
        if (sessionId != null && !sessionId.isBlank()) {
            String c = target(sessionId);
            if (c == null) throw new IllegalArgumentException("no conversation for session " + sessionId + " in " + id);
            surface.text(c, message);
            return "sent";
        }
        Set<String> all = ownerConversations();
        all.forEach(c -> surface.text(c, message));
        return "sent to " + all.size() + " conversation(s)";
    }

    /**
     * Where a send addressed to {@code ref} goes: a live session's conversation, or — for targets saved
     * to outlive a session (a routine runs after restarts and /reset) — an owner conversation named
     * directly ("123456789") or through any session of it ("tg-123456789", "tg-123456789-1a2b3c4d").
     */
    String target(String ref) {
        String c = conversation(ref);
        if (c != null) return c;
        Set<String> owners = ownerConversations();
        if (owners.contains(ref)) return ref;
        if (!ref.startsWith(prefix + "-")) return null;
        String rest = ref.substring(prefix.length() + 1);
        for (String o : owners) if (rest.equals(o) || rest.startsWith(o + "-")) return o;
        return null;
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    public boolean hasPendingSecret(String conversation) {
        synchronized (awaitingSecret) {
            Deque<PendingSecret> q = awaitingSecret.get(conversation);
            return q != null && !q.isEmpty();
        }
    }

    void promptSecret(String conversation, PendingSecret item) {
        surface.text(conversation, "🔐 " + item.prompt()
                + "\n(será apagado após salvar e não será enviado ao modelo; /cancel para desistir)");
    }

    void publish(KernelEvent ev) {
        OutputStream out = bus.get();
        if (out != null) PluginBase.publishSafe(ev, out);
    }

    static String json(Object o) {
        try { return KernelEvent.MAPPER.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static JsonNode tree(String payload) {
        try { return payload == null ? KernelEvent.MAPPER.createObjectNode() : KernelEvent.MAPPER.readTree(payload); }
        catch (Exception e) { return KernelEvent.MAPPER.createObjectNode(); }
    }
}
