// Shared file — included via //SOURCES by the generator (launcher/) and the mk8-registry tool. No JBang header.
// Needs kernel/KernelEvent.java (its MAPPER) and helpers/Plugins.java (versions) beside it.

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * RegistryClient — reading the public plugin registry (https://mk8.tools), the same way for everyone
 * who needs it: the generator (jbang mk8 new) outside any kernel, and the mk8-registry tool inside one.
 *
 *   catalog / detail      the plugin list and one plugin's page (versions, manifest, sha256)
 *   bundle(id, version)   one exact version's zip, its SHA-256 checked against the catalog and the
 *                         X-Checksum-Sha256 header — a mismatch is refused before anything is unpacked
 *   unpack(zip, id, dir)  safely: no escaping or hidden names, no binaries or scripts, size limits,
 *                         and nothing that would run code the SHA-256 does not cover (Plugins.runProblem)
 *   resolve(requires, …)  what a plugin's requires still needs, dependencies first
 *   recipe(name, version) an application recipe (which plugins, at which versions); cachedRecipe
 *                         keeps it in the cache like the packages
 *
 * The address is fixed (mk8.tools, or a test server set in-process); redirects are not followed, so
 * an answer cannot send a download elsewhere.
 */
final class RegistryClient {

    private RegistryClient() {}

    static final String DEFAULT_BASE = "https://mk8.tools";
    static String base = defaultBase();
    /** Optional Bearer token override (tests); when null, reads -Dmk8.registry.token or env MK8_REGISTRY_TOKEN. */
    static String tokenOverride = null;

    static String defaultBase() {
        String raw = System.getProperty("mk8.registry.url");
        if (raw == null || raw.isBlank()) raw = System.getenv("MK8_REGISTRY_URL");
        if (raw == null || raw.isBlank()) return DEFAULT_BASE;
        String s = raw.strip();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s.isEmpty() ? DEFAULT_BASE : s;
    }

    static String defaultToken() {
        if (tokenOverride != null) return tokenOverride.isBlank() ? null : tokenOverride.strip();
        String raw = System.getProperty("mk8.registry.token");
        if (raw == null || raw.isBlank()) raw = System.getenv("MK8_REGISTRY_TOKEN");
        return (raw == null || raw.isBlank()) ? null : raw.strip();
    }
    static long maxBundleBytes = 5L * 1024 * 1024;
    static final int MAX_FILES = 200;
    static final long MAX_UNPACKED = 20L * 1024 * 1024;
    static final Pattern REFUSED = Pattern.compile("(?i).*\\.(class|jar|db|sqlite|key|env|exe|dll|so|dylib|bat|cmd|ps1|sh)$");

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    // ── reading ───────────────────────────────────────────────────────────────

    static JsonNode getJson(String path) throws Exception {
        Answer r = get(path, "application/json", Duration.ofSeconds(20), 2_000_000);
        if (r.status() == 404) throw new IllegalArgumentException("not in the registry (" + base + path + ")");
        if (r.status() != 200) throw new IOException(base + path + " answered HTTP " + r.status());
        return KernelEvent.MAPPER.readTree(new String(r.body(), StandardCharsets.UTF_8));
    }

    /** One plugin's page: latest version (with its manifest and sha256) and every version. */
    static JsonNode detail(String id) throws Exception {
        return getJson("/api/plugins/" + id);
    }

    /** As {@link #detail}, null when the registry does not have it. */
    static JsonNode detailOrNull(String id) {
        try { return detail(id); }
        catch (IllegalArgumentException notThere) { return null; }
        catch (Exception e) { throw new IllegalStateException("could not read " + id + " from the registry: " + e.getMessage(), e); }
    }

    /** Every plugin in the catalog (id, latestVersion, capabilities, …). */
    static JsonNode catalog() throws Exception {
        return getJson("/api/plugins?limit=500").path("items");
    }

    /** One version's entry on a plugin's page; IllegalArgumentException when there is none. */
    static JsonNode versionEntry(JsonNode d, String version) {
        for (JsonNode x : d.path("versions")) if (version.equals(x.path("version").asText())) return x;
        if (version.equals(d.path("version").path("version").asText())) return d.path("version");
        throw new IllegalArgumentException(d.path("id").asText() + " has no version " + version);
    }

    /**
     * The zip of one exact version, checked: its SHA-256 must equal {@code expectedSha256} (from the
     * catalog) and the X-Checksum-Sha256 header when the server sends one.
     */
    static byte[] bundle(String id, String version, String expectedSha256) throws Exception {
        String expected = expectedSha256 == null ? "" : expectedSha256.toLowerCase(Locale.ROOT);
        if (!expected.matches("[0-9a-f]{64}")) throw new IllegalStateException("the catalog lists no SHA-256 for " + id + " " + version);
        Answer r = get("/api/plugins/" + id + "/versions/" + version + "/download", "application/zip",
                Duration.ofSeconds(60), maxBundleBytes);
        if (r.status() != 200) throw new IOException("download of " + id + " " + version + " answered HTTP " + r.status());
        String header = r.headers().firstValue("X-Checksum-Sha256").orElse("").toLowerCase(Locale.ROOT);
        String actual = sha256(r.body());
        if (!actual.equals(expected) || (!header.isEmpty() && !header.equals(expected)))
            throw new SecurityException("checksum mismatch for " + id + " " + version + ": catalog " + expected
                    + ", header " + (header.isEmpty() ? "(none)" : header) + ", downloaded " + actual + " — nothing was unpacked");
        return r.body();
    }

    // ── cache ─────────────────────────────────────────────────────────────────

    /** Set in-process (tests) to keep packages elsewhere. */
    static Path cacheOverride = null;

    /** Where downloaded packages are kept: MK8_CACHE_DIR, or ~/.mk8/cache. */
    static Path cacheDir() {
        if (cacheOverride != null) return cacheOverride;
        String env = System.getenv("MK8_CACHE_DIR");
        return env != null && !env.isBlank() ? Path.of(env) : Path.of(System.getProperty("user.home"), ".mk8", "cache");
    }

    /**
     * One exact version, from the cache when it is there and intact, else downloaded (checked) and
     * kept: {@code <id>-<version>.zip} beside its {@code .sha256}. A cached zip whose hash no longer
     * matches its .sha256 is discarded and fetched again; offline it is an error, never used.
     * Offline nothing is asked of mk8.tools: a version not in the cache is an error.
     */
    static byte[] cachedBundle(String id, String version, boolean offline) throws Exception {
        return cachedBundle(cacheDir(), id, version, offline);
    }

    static byte[] cachedBundle(Path dir, String id, String version, boolean offline) throws Exception {
        if (!id.matches("[a-z0-9][a-z0-9-]{1,62}") || !version.matches("\\d+\\.\\d+\\.\\d+(?:[-+][0-9A-Za-z.-]+)?"))
            throw new IllegalArgumentException("not a plugin id and version: " + id + "@" + version);
        Path zip = dir.resolve(id + "-" + version + ".zip"), sum = dir.resolve(id + "-" + version + ".sha256");
        if (Files.isRegularFile(zip) && Files.isRegularFile(sum)) {
            byte[] b = Files.readAllBytes(zip);
            if (sha256(b).equals(Files.readString(sum).strip())) return b;
            Files.deleteIfExists(zip);
            Files.deleteIfExists(sum);
            if (offline) throw new SecurityException(id + " " + version + " in the cache (" + dir + ") was altered; it was removed — connect to fetch it again");
        }
        if (offline) throw new IOException(id + " " + version + " is not in the cache (" + dir + "); connect to mk8.tools once");
        String expected = versionEntry(detail(id), version).path("sha256").asText("");
        byte[] b = bundle(id, version, expected);
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "." + id, ".part");
        Files.write(tmp, b);
        Files.move(tmp, zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        Files.writeString(sum, sha256(b) + "\n");
        return b;
    }

    /**
     * The mk8.tools account a publishing token belongs to (GET /api/me); null when the registry
     * cannot say (an older one, without /api/me). IllegalStateException when it refuses the token.
     */
    static String whoami(String token) throws Exception {
        Answer r = get("/api/me", "application/json", Duration.ofSeconds(20), 100_000, token);
        if (r.status() == 401) throw new IllegalStateException(base + " refused the publishing token: it may be revoked");
        if (r.status() == 404) return null;
        if (r.status() != 200) throw new IOException(base + "/api/me answered HTTP " + r.status());
        String u = KernelEvent.MAPPER.readTree(new String(r.body(), StandardCharsets.UTF_8)).path("username").asText("");
        return u.isBlank() ? null : u;
    }

    // ── recipes ───────────────────────────────────────────────────────────────

    static final Pattern RECIPE_VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?");

    /** The recipes on the registry whose name or description contains {@code query} (all when blank). */
    static JsonNode recipes(String query) throws Exception {
        String q = query == null || query.isBlank() ? "" : "?q=" + java.net.URLEncoder.encode(query.strip(), StandardCharsets.UTF_8);
        return getJson("/api/recipes" + q).path("items");
    }

    /**
     * A recipe as published: one version, or the latest when {@code version} is null.
     * IllegalArgumentException when the registry does not have it.
     */
    static JsonNode recipe(String name, String version) throws Exception {
        checkRecipe(name, version);
        String v = version != null ? version : getJson("/api/recipes/" + name).path("latestVersion").asText("");
        if (!RECIPE_VERSION.matcher(v).matches()) throw new IOException("the registry gave no version for the recipe " + name);
        JsonNode r = getJson("/api/recipes/" + name + "/versions/" + v);
        if (!name.equals(r.path("recipe").asText()) || !v.equals(r.path("version").asText()))
            throw new IOException("the registry answered another recipe for " + name + "@" + v);
        return r;
    }

    /**
     * A recipe from the cache ({@code recipes/<name>-<version>.json}), else from the registry and
     * kept. A published version never changes, so a cached one is used as it is. With no version:
     * online, the latest on the registry; offline, the newest in the cache.
     */
    static JsonNode cachedRecipe(String name, String version, boolean offline) throws Exception {
        checkRecipe(name, version);
        Path dir = cacheDir().resolve("recipes");
        if (version == null && offline) version = newestCached(dir, name);
        if (version != null) {
            Path f = dir.resolve(name + "-" + version + ".json");
            if (Files.isRegularFile(f)) return KernelEvent.MAPPER.readTree(f.toFile());
        }
        if (offline) throw new IOException("the recipe " + name + (version == null ? "" : "@" + version)
                + " is not in the cache (" + dir + "); connect to mk8.tools once");
        JsonNode r = recipe(name, version);
        Files.createDirectories(dir);
        Path f = dir.resolve(name + "-" + r.path("version").asText() + ".json");
        Path tmp = Files.createTempFile(dir, "." + name, ".part");
        Files.writeString(tmp, KernelEvent.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(r));
        Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        return r;
    }

    private static void checkRecipe(String name, String version) {
        if (name == null || !name.matches("[a-z0-9][a-z0-9-]{1,62}") || (version != null && !RECIPE_VERSION.matcher(version).matches()))
            throw new IllegalArgumentException("not a recipe name and version: " + name + (version == null ? "" : "@" + version));
    }

    /** The newest version of a recipe in the cache, null when there is none. */
    private static String newestCached(Path dir, String name) throws IOException {
        if (!Files.isDirectory(dir)) return null;
        String best = null;
        try (var s = Files.list(dir)) {
            for (Path f : s.toList()) {
                String n = f.getFileName().toString();
                if (!n.startsWith(name + "-") || !n.endsWith(".json")) continue;
                String v = n.substring(name.length() + 1, n.length() - 5);
                if (RECIPE_VERSION.matcher(v).matches() && (best == null || newer(v, best))) best = v;
            }
        }
        return best;
    }

    /** a > b by major.minor.patch; a release is newer than its pre-release. */
    private static boolean newer(String a, String b) {
        String[] x = a.split("-", 2)[0].split("\\."), y = b.split("-", 2)[0].split("\\.");
        for (int i = 0; i < 3; i++) {
            int c = Long.compare(Long.parseLong(x[i]), Long.parseLong(y[i]));
            if (c != 0) return c > 0;
        }
        return !a.contains("-") && b.contains("-");
    }

    static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    /** An answer, its body read up to a limit. */
    record Answer(int status, java.net.http.HttpHeaders headers, byte[] body) {}

    private static Answer get(String path, String accept, Duration timeout, long maxBytes) throws Exception {
        return get(path, accept, timeout, maxBytes, defaultToken());
    }

    /** Tries of one GET: a gateway error (502, 503, 504) or a failed connection is tried again. */
    static final int ATTEMPTS = 3;
    /** The wait before the n-th retry is n times this (tests shorten it). */
    static long retryDelayMs = 2_000;

    /**
     * One GET to mk8.tools. A GET changes nothing, so a passing failure of the site's gateway, or of
     * the connection, is tried again ({@link #ATTEMPTS} in all, waiting a little more each time): a
     * new application downloads dozens of packages in a row, and one bad answer would undo it all.
     */
    private static Answer get(String path, String accept, Duration timeout, long maxBytes, String token) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                Answer a = getOnce(path, accept, timeout, maxBytes, token);
                if (attempt >= ATTEMPTS || (a.status() != 502 && a.status() != 503 && a.status() != 504)) return a;
            } catch (java.net.ConnectException | java.net.http.HttpTimeoutException e) {
                if (attempt >= ATTEMPTS) throw e;
            }
            Thread.sleep(retryDelayMs * attempt);
        }
    }

    private static Answer getOnce(String path, String accept, Duration timeout, long maxBytes, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
                .header("Accept", accept).header("User-Agent", "MK8 registry client").GET();
        if (token != null) b.header("Authorization", "Bearer " + token);
        HttpResponse<InputStream> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        byte[] body;
        try (InputStream in = r.body()) {
            body = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
        }
        if (body.length > maxBytes) throw new IOException(base + path + " answered more than " + maxBytes + " bytes");
        return new Answer(r.statusCode(), r.headers(), body);
    }

    // ── unpacking ─────────────────────────────────────────────────────────────

    /**
     * Unpacks a bundle into {@code dir} (replaced): files at the zip root or inside one "<id>/" folder.
     * Refuses absolute or escaping names, hidden or "_" entries, binaries and scripts, and too many or
     * too large files (counted while reading, so a zip bomb stops early). Nothing is kept on failure.
     */
    static List<String> unpack(byte[] zip, String id, Path dir) throws Exception {
        record Entry(String name, byte[] data) {}
        List<Entry> entries = new ArrayList<>();
        long total = 0;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            byte[] buf = new byte[16 * 1024];
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (e.isDirectory()) continue;
                if (entries.size() >= MAX_FILES) throw new SecurityException("package has more than " + MAX_FILES + " files");
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                int n;
                while ((n = z.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_UNPACKED) throw new SecurityException("package unpacks to more than " + MAX_UNPACKED + " bytes");
                    data.write(buf, 0, n);
                }
                entries.add(new Entry(name, data.toByteArray()));
            }
        }
        if (entries.isEmpty()) throw new IOException("empty package");
        boolean nested = entries.stream().allMatch(x -> x.name().startsWith(id + "/"));
        List<String> names = new ArrayList<>();
        for (Entry x : entries) {
            String name = nested ? x.name().substring(id.length() + 1) : x.name();
            checkName(name);
            names.add(name);
        }
        if (!names.contains("plugin.json")) throw new IOException("package without plugin.json at its root");
        java.util.Map<String, String> sources = new java.util.TreeMap<>();
        JsonNode manifest = null;
        for (int i = 0; i < entries.size(); i++) {
            String n = names.get(i);
            if (n.equals("plugin.json")) manifest = KernelEvent.MAPPER.readTree(entries.get(i).data());
            else if (n.matches("(?i).*\\.(java|jsh|kt|groovy)$")) sources.put(n, new String(entries.get(i).data(), StandardCharsets.UTF_8));
        }
        String runs = Plugins.runProblem(manifest, sources);
        if (runs != null) throw new SecurityException("package would run code its SHA-256 does not cover — " + runs);

        deleteTree(dir);
        Files.createDirectories(dir);
        try {
            for (int i = 0; i < entries.size(); i++) {
                Path t = dir.resolve(names.get(i)).normalize();
                if (!t.startsWith(dir)) throw new SecurityException("entry escapes the folder: " + names.get(i));
                Files.createDirectories(t.getParent());
                Files.write(t, entries.get(i).data(), StandardOpenOption.CREATE_NEW);
            }
        } catch (Exception e) {
            deleteTree(dir);
            throw e;
        }
        Collections.sort(names);
        return names;
    }

    static void checkName(String name) {
        if (name.isEmpty() || name.startsWith("/") || name.contains(":") || name.indexOf('\0') >= 0)
            throw new SecurityException("unsafe entry name: " + name);
        for (String part : name.split("/"))
            if (part.isEmpty() || part.equals("..") || part.startsWith(".") || part.startsWith("_"))
                throw new SecurityException("unsafe entry name: " + name);
        if (REFUSED.matcher(name).matches()) throw new SecurityException("binary or script file refused: " + name);
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var w = Files.walk(dir)) {
            for (Path p : w.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    // ── dependencies ──────────────────────────────────────────────────────────

    /**
     * What a plugin's requires still needs, in install order (dependencies first, transitively).
     * fetch: plugins on mk8.tools to get first — a required plugin, or the only one that offers a
     * required capability (with several, none is chosen); app: what must already be there and the
     * registry cannot give, each with who needs it.
     */
    record Deps(List<String> fetch, List<String> app) {}

    static Deps resolve(JsonNode requires, String forId, Set<String> installedIds, Set<String> installedCaps,
                        Function<String, JsonNode> detailOrNull, Supplier<JsonNode> catalog) {
        return resolve(requires, forId, installedIds, installedCaps, detailOrNull, catalog, null);
    }

    /** As above; with {@code platform} (this MK8's version) a plugin that needs a newer one is listed in app. */
    static Deps resolve(JsonNode requires, String forId, Set<String> installedIds, Set<String> installedCaps,
                        Function<String, JsonNode> detailOrNull, Supplier<JsonNode> catalog, String platform) {
        List<String> fetch = new ArrayList<>(), app = new ArrayList<>();
        Set<String> seen = new HashSet<>(installedIds);
        JsonNode[] items = {null};
        class Walk {
            void requires(JsonNode req, String by) {
                String gap = platform == null ? null : Plugins.platformGap(req, platform);
                if (gap != null) app.add(gap + " (needed by " + by + ")");
                for (JsonNode n : req.path("plugins")) plugin(n.asText(), by);
                for (JsonNode n : req.path("capabilities")) {
                    String c = n.asText();
                    if (installedCaps.contains(c)) continue;
                    if (items[0] == null) items[0] = catalog.get();
                    List<String> offers = new ArrayList<>();
                    for (JsonNode it : items[0]) for (JsonNode x : it.path("capabilities")) if (x.asText().equals(c)) { offers.add(it.path("id").asText()); break; }
                    // Only an unambiguous offer is fetched: with two, the newest would win, and anyone can publish.
                    if (offers.size() == 1) plugin(offers.get(0), by);
                    else if (offers.isEmpty()) app.add("the capability " + c + " (needed by " + by + "; no plugin on mk8.tools offers it)");
                    else app.add("the capability " + c + " (needed by " + by + "; several plugins on mk8.tools offer it: "
                            + String.join(", ", offers) + " — install the one you trust by its id)");
                }
            }
            void plugin(String id, String by) {
                if (!seen.add(id)) return;
                JsonNode d = detailOrNull.apply(id);
                if (d == null) { app.add("the plugin " + id + " (needed by " + by + "; part of the application, not on mk8.tools)"); return; }
                requires(d.path("version").path("manifest").path("requires"), id);     // its own needs first
                fetch.add(id);
            }
        }
        new Walk().requires(requires, forId);
        return new Deps(fetch, app);
    }
}
