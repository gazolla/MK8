///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/Workspace.java
//SOURCES ../../helpers/Net.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;

/**
 * BrowserTool — HTTP fetch, JS-aware page reading, and binary download.
 *
 * Capability: tool.browser.fetch
 *   op:read     → Fetches URL via Jina AI Reader (renders JS, returns clean Markdown). Best for modern sites.
 *                 The URL is sent to the third-party service r.jina.ai, which fetches it.
 *   op:fetch    → Raw GET, returns HTML/JSON/plain text. Fast but no JS rendering.
 *   op:download → GET URL, save bytes to workspace/. Rejects HTML responses.
 *
 * Marked internal:true — visible to researcher/writer (seeInternalTools), not to assistant.
 * Every URL — and every redirect — must reach the public internet (helpers/Net.java: no localhost,
 * no private network). A download stops at MAX_DOWNLOAD_BYTES.
 */
public class BrowserTool {

    static final int     DEFAULT_MAX_CHARS = 8000;
    static final int     MAX_CHARS_LIMIT   = 100_000;
    static final long    MAX_TEXT_BYTES    = 4L * 1024 * 1024;
    static final long    MAX_DOWNLOAD_BYTES = 100L * 1024 * 1024;
    static final String  JINA_PREFIX       = "https://r.jina.ai/";
    static final String  USER_AGENT        =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/125.0.0.0 Safari/537.36";

    static final Path    WORKSPACE = Workspace.ROOT;

    public static void main(String[] args) throws Exception {
        Files.createDirectories(WORKSPACE);
        System.out.println("[TOOL-BROWSER] Starting. Workspace: " + WORKSPACE);
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, BrowserTool::handle);
    }

    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);

        if (!"capability.tool.browser.fetch".equals(event.type())) return;

        try {
            JsonNode payload = KernelEvent.MAPPER.readTree(event.payload());
            JsonNode input   = payload.has("input") ? payload.get("input") : KernelEvent.MAPPER.createObjectNode();
            String op  = input.path("op").asText("");
            String url = input.path("url").asText("").trim();

            if (url.isBlank()) throw new IllegalArgumentException("'url' is required");
            if (!url.startsWith("http://") && !url.startsWith("https://"))
                throw new IllegalArgumentException("Only http/https URLs are supported");
            int maxChars = Math.clamp(input.path("maxChars").asInt(DEFAULT_MAX_CHARS), 1, MAX_CHARS_LIMIT);

            String result = switch (op) {
                case "read"     -> opRead(url, maxChars);
                case "fetch"    -> opFetch(url, maxChars);
                case "download" -> opDownload(url, input.path("dest").asText(""),
                        saved -> Workspace.announce(saved, event, "tool-browser", out));
                default         -> throw new IllegalArgumentException(
                        "Unknown op: '" + op + "'. Use 'read' (JS-rendered Markdown), " +
                        "'fetch' (raw HTML), or 'download' (binary to workspace/)");
            };

            PluginBase.publish(
                    KernelEvent.withCorrelation("capability.result",
                            KernelEvent.MAPPER.writeValueAsString(Map.of("result", result)),
                            "tool-browser", event.correlationId(), event.sessionId()),
                    out);
            log("op=" + op + " url=" + shorten(url, 80), out);

        } catch (Exception e) {
            PluginBase.publish(
                    KernelEvent.withCorrelation("capability.error",
                            KernelEvent.MAPPER.writeValueAsString(Map.of("reason", String.valueOf(e.getMessage()))),
                            "tool-browser", event.correlationId(), event.sessionId()),
                    out);
            log("ERROR: " + e.getMessage(), out);
        }
    }

    // ── op: read (Jina AI — JS-aware, returns clean Markdown) ────────────────

    static String opRead(String url, int maxChars) throws Exception {
        Net.requirePublic(URI.create(url));                  // Jina would fetch it, but refuse internal targets here
        String jinaUrl = JINA_PREFIX + url;
        var resp = Net.get(URI.create(jinaUrl), u -> request(u, 45), Net.limitedBytes(MAX_TEXT_BYTES));
        assertOk(resp.statusCode(), jinaUrl);
        return truncate(new String(resp.body(), java.nio.charset.StandardCharsets.UTF_8), maxChars);
    }

    // ── op: fetch (raw HTTP, no JS) ───────────────────────────────────────────

    static String opFetch(String url, int maxChars) throws Exception {
        var resp = Net.get(URI.create(url), u -> request(u, 30), Net.limitedBytes(MAX_TEXT_BYTES));
        assertOk(resp.statusCode(), url);

        String ct = contentType(resp);
        if (isBinary(ct))
            throw new IllegalStateException(
                    "URL returns binary content (" + ct + "). Use op:download to save it to workspace/.");

        return truncate(new String(resp.body(), java.nio.charset.StandardCharsets.UTF_8), maxChars);
    }

    static String truncate(String body, int maxChars) {
        if (body.length() <= maxChars) return body;
        return body.substring(0, maxChars) + "\n...[truncated at " + maxChars + " of " + body.length() + " chars]";
    }

    // ── op: download ──────────────────────────────────────────────────────────

    static String opDownload(String url, String dest,
                             java.util.function.Consumer<Path> onSaved) throws Exception {
        String filename = dest.isBlank() ? filenameFromUrl(url) : stripWorkspacePrefix(dest);
        Path target = SafePath.resolveWithin(WORKSPACE, filename);
        Files.createDirectories(target.getParent());

        Path temp = Files.createTempFile(WORKSPACE, ".dl-", ".tmp");
        try {
            var resp = Net.get(URI.create(url), u -> request(u, 120), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = resp.body()) {
                assertOk(resp.statusCode(), url);
                copyLimited(in, temp);
            }

            if (dest.isBlank()) {
                String better = resolveFilename(url, resp);
                if (!better.equals(filename)) {
                    try {
                        Path candidate = SafePath.resolveWithin(WORKSPACE, better);
                        target   = candidate;
                        filename = better;
                    } catch (SecurityException ignored) {}
                }
            }

            String ct = contentType(resp);
            if (ct.contains("text/html") || ct.contains("text/xhtml")) {
                Files.deleteIfExists(temp);
                throw new IllegalStateException(
                        "URL returned HTML, not a binary file. " +
                        "Use op:read or op:fetch to retrieve the page and find the direct file URL, " +
                        "then call op:download with that direct URL.");
            }

            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            Files.deleteIfExists(temp);
            throw e;
        }

        long size = Files.size(target);
        onSaved.accept(target);
        log("download → workspace/" + filename + " (" + size + " bytes)", null);
        return "saved " + filename + " (" + humanSize(size) + ") → workspace/" + filename;
    }

    /** Copies the body to {@code temp}, refusing anything larger than MAX_DOWNLOAD_BYTES. */
    static void copyLimited(InputStream in, Path temp) throws java.io.IOException {
        try (OutputStream os = Files.newOutputStream(temp)) {
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > MAX_DOWNLOAD_BYTES)
                    throw new java.io.IOException("download larger than " + humanSize(MAX_DOWNLOAD_BYTES) + ": refused");
                os.write(buf, 0, n);
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    static HttpRequest.Builder request(URI uri, int timeoutSecs) {
        return HttpRequest.newBuilder()
                .uri(uri)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.5")
                .timeout(Duration.ofSeconds(timeoutSecs));
    }

    static void assertOk(int status, String url) {
        if (status < 200 || status >= 300)
            throw new RuntimeException("HTTP " + status + " for " + url);
    }

    static String contentType(HttpResponse<?> resp) {
        return resp.headers().firstValue("Content-Type").orElse("").toLowerCase();
    }

    static boolean isBinary(String ct) {
        return ct.startsWith("image/") || ct.startsWith("video/") || ct.startsWith("audio/")
                || ct.contains("octet-stream") || ct.contains("pdf");
    }

    static String filenameFromUrl(String url) {
        String path = URI.create(url).getPath();
        String last = path.substring(path.lastIndexOf('/') + 1);
        return last.isBlank() ? "download.bin" : last;
    }

    static String stripWorkspacePrefix(String dest) {
        if (dest.startsWith("workspace/")) return dest.substring("workspace/".length());
        if (dest.equals("workspace"))      return "";
        return dest;
    }

    static String humanSize(long bytes) {
        if (bytes < 1024)           return bytes + " B";
        if (bytes < 1024 * 1024)    return String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }

    static String resolveFilename(String url, HttpResponse<?> resp) {
        String cd = resp.headers().firstValue("Content-Disposition").orElse("");
        if (cd.contains("filename=")) {
            String fn = cd.replaceAll(".*filename=[\"']?([^\"';]+)[\"']?.*", "$1").trim();
            if (!fn.isBlank() && !fn.equals(cd)) return fn;
        }
        String path = URI.create(url).getPath();
        String last = path.substring(path.lastIndexOf('/') + 1);
        if (!last.isBlank()) return last;
        String ct  = contentType(resp);
        String ext = ct.contains("jpeg") || ct.contains("jpg") ? ".jpg"
                   : ct.contains("png")  ? ".png"
                   : ct.contains("gif")  ? ".gif"
                   : ct.contains("webp") ? ".webp"
                   : ct.contains("pdf")  ? ".pdf"
                   : ".bin";
        return "download" + ext;
    }

    static void log(String msg, OutputStream out) {
        System.out.println("[TOOL-BROWSER] " + msg);
    }

    static String shorten(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) + "…" : s;
    }
}
