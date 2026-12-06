///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/SecretClient.java
//SOURCES ../../helpers/Workspace.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * TranscribeTool — speech to text: a recorded audio file in the workspace becomes its text.
 *
 * Capability: tool.audio.transcribe {file, language?} → {result: the text}
 * Engine: an OpenAI-style transcription endpoint that takes the audio as base64 JSON — by default
 * OpenRouter's /api/v1/audio/transcriptions with openai/gpt-transcribe, paid with the same
 * OPENROUTER_API_KEY as the agents (environment, else the vault). MK8_TRANSCRIBE_URL and
 * MK8_TRANSCRIBE_MODEL choose another endpoint or model. Telegram's voice notes (OGG/Opus) go as
 * they are; mp3, wav, m4a, flac and webm too. At most 25 MB.
 */
public class TranscribeTool {

    static final String URL   = env("MK8_TRANSCRIBE_URL", "https://openrouter.ai/api/v1/audio/transcriptions");
    static final String MODEL = env("MK8_TRANSCRIBE_MODEL", "openai/gpt-transcribe");
    static final long MAX_BYTES = 25L * 1024 * 1024;
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public static void main(String[] args) throws Exception {
        System.out.println("[TOOL-TRANSCRIBE] Starting. Model: " + MODEL + " · workspace: " + Workspace.ROOT);
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, TranscribeTool::handle);
    }

    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        if (!"capability.tool.audio.transcribe".equals(event.type())) return;
        String type, body;
        try {
            JsonNode payload = KernelEvent.MAPPER.readTree(event.payload());
            JsonNode in = payload.has("input") ? payload.get("input") : payload;
            String text = transcribe(audio(in.path("file").asText("")), in.path("language").asText(""));
            type = "capability.result";
            body = KernelEvent.MAPPER.writeValueAsString(Map.of("result", text));
        } catch (Exception e) {
            type = "capability.error";
            body = KernelEvent.MAPPER.writeValueAsString(Map.of("reason", String.valueOf(e.getMessage())));
            System.out.println("[TOOL-TRANSCRIBE] ERROR: " + e.getMessage());
        }
        PluginBase.publish(KernelEvent.withCorrelation(type, body, "tool-transcribe",
                event.correlationId(), event.sessionId()), out);
    }

    /** The audio file inside the workspace (a relative path; "workspace/" in front is accepted). */
    static Path audio(String file) {
        String rel = file.replace('\\', '/').strip();
        if (rel.startsWith("workspace/")) rel = rel.substring("workspace/".length());
        if (rel.isEmpty()) throw new IllegalArgumentException("file is required: the audio's path in the workspace");
        if (Path.of(rel).isAbsolute() || rel.startsWith("/")) throw new SecurityException("use a path relative to the workspace: " + file);
        Path p = Workspace.ROOT.resolve(rel).normalize();
        if (!p.startsWith(Workspace.ROOT)) throw new SecurityException("outside the workspace: " + file);
        if (!Files.isRegularFile(p)) throw new IllegalArgumentException("audio file not found in the workspace: " + rel);
        return p;
    }

    /** The format name the endpoint expects, from the file's extension. */
    static String format(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        String ext = n.contains(".") ? n.substring(n.lastIndexOf('.') + 1) : "";
        return switch (ext) {
            case "ogg", "oga", "opus" -> "ogg";
            case "mp3", "mpga", "mpeg" -> "mp3";
            case "m4a", "mp4", "aac" -> "m4a";
            case "wav", "flac", "webm" -> ext;
            default -> throw new IllegalArgumentException("not an audio file this tool reads (ogg, mp3, wav, m4a, flac, webm): " + p.getFileName());
        };
    }

    static String transcribe(Path p, String language) throws Exception {
        String format = format(p);
        long size = Files.size(p);
        if (size == 0) throw new IllegalArgumentException("the audio file is empty: " + p.getFileName());
        if (size > MAX_BYTES) throw new IllegalArgumentException("audio too large: " + size / (1024 * 1024) + " MB (at most 25 MB)");
        String key = apiKey();
        if (key == null || key.isBlank())
            throw new IllegalStateException("OPENROUTER_API_KEY is not set: ask the owner to provide it (it is kept in the vault)");

        ObjectNode req = KernelEvent.MAPPER.createObjectNode().put("model", MODEL);
        req.putObject("input_audio").put("data", Base64.getEncoder().encodeToString(Files.readAllBytes(p))).put("format", format);
        if (!language.isBlank()) req.put("language", language.strip());

        HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(URL))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMinutes(3))
                .POST(HttpRequest.BodyPublishers.ofString(KernelEvent.MAPPER.writeValueAsString(req)))
                .build(), HttpResponse.BodyHandlers.ofString());
        JsonNode body = KernelEvent.MAPPER.readTree(r.body().isBlank() ? "{}" : r.body());
        if (r.statusCode() != 200) {
            String msg = body.path("error").path("message").asText("");
            throw new RuntimeException("transcription service returned HTTP " + r.statusCode() + (msg.isBlank() ? "" : ": " + msg));
        }
        JsonNode usage = body.path("usage");
        System.out.println("[TOOL-TRANSCRIBE] " + p.getFileName() + " (" + size / 1024 + " KB) → "
                + body.path("text").asText("").length() + " chars"
                + (usage.isObject() ? " · " + usage.path("seconds").asText("?") + " s, US$ " + usage.path("cost").asText("?") : ""));
        return body.path("text").asText("").strip();
    }

    /** An environment variable (no round trip), else the vault — where the owner provides keys. */
    static String apiKey() {
        String k = System.getenv("OPENROUTER_API_KEY");
        return k != null && !k.isBlank() ? k : SecretClient.get("OPENROUTER_API_KEY");
    }

    static String env(String name, String fallback) {
        return Optional.ofNullable(System.getenv(name)).filter(v -> !v.isBlank()).orElse(fallback);
    }
}
