///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/Log.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/Workspace.java
//SOURCES MemoryIndex.java
//DEPS org.xerial:sqlite-jdbc:3.46.1.3

import com.fasterxml.jackson.databind.JsonNode;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * ContextPlugin — the single owner of Kiwi's identity files (mind/Soul.md, User.md, Goal.md,
 * Journal.md). Every agent reads and writes them only through these capabilities, never from
 * disk, so there is one source of truth and one place that enforces the rules.
 *
 *   context.status {}                          → which files exist, Soul ratified?, journal size,
 *                                                and the owner's profile (userProfile) when it exists
 *   context.load   {scope, limit?}             → file content (journal: only the last entries);
 *                                                 a missing file returns its template (template:true)
 *   context.save   {scope, content, kind?, ratified?}
 *                                              → soul/user/goal/summary: replace the file;
 *                                                journal: append one dated entry (append-only)
 *   context.search {query, k?}                 → the k journal entries most relevant to query
 *                                                (FTS5 index, see MemoryIndex)
 *
 * The journal grows forever, so nobody reads it whole: the steward works from the summary
 * (Summary.md — its own condensed reflection, size-capped), the last few entries and a search.
 * That keeps what goes into an LLM call bounded however long the journal gets.
 *
 * Rules (from docs/steward-design.md §2):
 *   - each scope has its writers (plugin.json "context.owners"; the caller is event.source());
 *   - Soul.md is the constitution: it is only saved with ratified:true, which the assistant
 *     may set only after the user explicitly approved the text;
 *   - the journal is never rewritten and never loaded whole; the summary is capped in size.
 */
public class ContextPlugin {

    static final String SOURCE_ID = "context";
    static final List<String> SCOPES = List.of("soul", "user", "goal", "journal", "summary");
    static final String RATIFIED_MARK = "<!-- ratified: ";
    static final String ENTRY_PREFIX  = "- [";
    static final String COVERS_MARK   = "<!-- covers: ";
    static final java.util.regex.Pattern ENTRY =
            java.util.regex.Pattern.compile("^- \\[([^\\]]+)\\] (\\S+) — (.*)$", java.util.regex.Pattern.DOTALL);
    static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    static final Object LOCK = new Object();

    // Set from plugin.json at start; tests set them directly.
    static volatile Path mindDir      = mindDirDefault();
    static volatile Path templatesDir = Path.of("templates").toAbsolutePath();
    static volatile Map<String, Set<String>> owners = Map.of();
    static volatile int  journalTail  = 20;
    static volatile int  summaryMaxChars = 4000;
    static volatile int  searchK      = 5;
    private static MemoryIndex index;          // follows mindDir (tests switch it)
    private static Path        indexDir;

    public static void main(String[] args) throws Exception {
        KernelEvent.initLogging();
        configure(KernelEvent.MAPPER.readTree(Path.of("plugin.json").toFile()).path("context"));
        Log.rawInfo("[CONTEXT] Starting. mind/ = " + mindDir);
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, ContextPlugin::handle);
    }

    /** MK8_MIND_DIR, else <Kiwi project>/mind. */
    static Path mindDirDefault() {
        String env = System.getenv("MK8_MIND_DIR");
        return env != null && !env.isBlank() ? Path.of(env) : Workspace.PROJECT_ROOT.resolve("mind");
    }

    static void configure(JsonNode cfg) {
        Map<String, Set<String>> o = new HashMap<>();
        cfg.path("owners").fields().forEachRemaining(e -> {
            Set<String> ids = new HashSet<>();
            e.getValue().forEach(v -> ids.add(v.asText()));
            o.put(e.getKey(), Set.copyOf(ids));
        });
        owners = Map.copyOf(o);
        journalTail = cfg.path("journalTail").asInt(20);
        summaryMaxChars = cfg.path("summaryMaxChars").asInt(4000);
        searchK = cfg.path("searchK").asInt(5);
    }

    static void handle(String json, OutputStream out) throws Exception {
        Log.configure(SOURCE_ID, out);
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        try {
            Object result = switch (event.type()) {
                case "capability.context.status" -> status();
                case "capability.context.load"   -> load(input(event));
                case "capability.context.save"   -> save(event.source(), input(event));
                case "capability.context.search" -> search(input(event));
                default -> null;   // bids are answered by PluginBase
            };
            if (result != null) reply("capability.result", event, Map.of("result", result), out);
        } catch (IllegalArgumentException | IllegalStateException e) {
            Log.rawInfo("[CONTEXT] refused " + event.type() + " from " + event.source() + ": " + e.getMessage());
            reply("capability.error", event, Map.of("reason", e.getMessage()), out);
        }
    }

    // ── Capabilities ──────────────────────────────────────────────────────────

    static Map<String, Object> status() throws Exception {
        Map<String, Object> s = new LinkedHashMap<>();
        for (String scope : SCOPES) {
            Path f = file(scope);
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("exists", Files.exists(f));
            if (Files.exists(f)) e.put("updatedAt", Files.getLastModifiedTime(f).toString());
            if (scope.equals("soul"))    e.put("ratified", Files.exists(f) && read(f).startsWith(RATIFIED_MARK));
            if (scope.equals("journal")) {
                int n = Files.exists(f) ? entries(read(f)).size() : 0;
                e.put("entries", n);
                e.put("unsummarized", n - covered());   // entries newer than the last summary
            }
            s.put(scope, e);
        }
        boolean bootstrapped = (boolean) ((Map<?, ?>) s.get("user")).get("exists")
                            && (boolean) ((Map<?, ?>) s.get("soul")).get("ratified");
        s.put("bootstrapped", bootstrapped);
        // Every conversation starts with this call and needs the owner's profile: hand it over
        // here instead of costing a second call.
        if (Files.exists(file("user"))) s.put("userProfile", read(file("user")));
        return s;
    }

    static Map<String, Object> load(JsonNode in) throws Exception {
        String scope = scope(in);
        Path f = file(scope);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("scope", scope);
        if (!Files.exists(f)) {
            r.put("exists", false);
            r.put("template", true);
            r.put("content", template(scope));
            return r;
        }
        r.put("exists", true);
        if (scope.equals("journal")) {
            List<String> all = entries(read(f));
            int limit = Math.max(1, in.path("limit").asInt(journalTail));
            r.put("totalEntries", all.size());
            r.put("content", String.join("\n", all.subList(Math.max(0, all.size() - limit), all.size())));
        } else {
            r.put("content", read(f));
        }
        return r;
    }

    static String save(String caller, JsonNode in) throws Exception {
        String scope = scope(in);
        Set<String> allowed = owners.getOrDefault(scope, Set.of());
        if (!allowed.contains(caller))
            throw new IllegalStateException(scope + " can only be written by " + allowed + ", not by " + caller);
        String content = in.path("content").asText("").strip();
        if (content.isEmpty()) throw new IllegalArgumentException("content is required");

        synchronized (LOCK) {
            Files.createDirectories(mindDir);
            Path f = file(scope);
            String now = LocalDateTime.now().format(TS);
            switch (scope) {
                case "journal" -> {
                    String kind = in.path("kind").asText("nota").strip().replaceAll("\\s+", "-");
                    if (kind.isEmpty()) kind = "nota";
                    String entry = ENTRY_PREFIX + now + "] " + kind + " — " + content.replace("\n", "\n  ");
                    MemoryIndex idx = index();             // synced with the file *before* it changes
                    String current = Files.exists(f) ? read(f) : "# Journal\n";
                    write(f, current.stripTrailing() + "\n" + entry + "\n");
                    idx.add(parse(entry));                 // same lock: file and index move together
                }
                case "summary" -> {
                    if (content.length() > summaryMaxChars)
                        throw new IllegalArgumentException("summary too long (" + content.length() + " chars, max "
                                + summaryMaxChars + "): condense it further");
                    int covers = Files.exists(file("journal")) ? entries(read(file("journal"))).size() : 0;
                    write(f, COVERS_MARK + covers + " entries -->\n" + withoutMarks(content) + "\n");
                }
                case "soul" -> {
                    if (!in.path("ratified").asBoolean(false))
                        throw new IllegalStateException("Soul.md is only saved after the user explicitly ratifies the text (ratified:true)");
                    write(f, RATIFIED_MARK + now + " -->\n" + withoutMarks(content) + "\n");
                }
                default -> write(f, content + "\n");
            }
            Log.rawInfo("[CONTEXT] " + caller + " saved " + scope);
            return scope + " saved";
        }
    }

    static Map<String, Object> search(JsonNode in) throws Exception {
        String query = in.path("query").asText("").strip();
        if (query.isEmpty()) throw new IllegalArgumentException("query is required");
        int k = Math.max(1, Math.min(20, in.path("k").asInt(searchK)));
        synchronized (LOCK) {
            List<Map<String, String>> matches = new ArrayList<>();
            for (MemoryIndex.Entry e : index().search(query, k))
                matches.add(Map.of("ts", e.ts(), "kind", e.kind(), "content", e.content()));
            Path j = file("journal");
            return Map.of("query", query, "matches", matches,
                    "totalEntries", Files.exists(j) ? entries(read(j)).size() : 0);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** The index of the current mind/, opened (and synced with Journal.md) on first use. Call under LOCK. */
    static MemoryIndex index() throws Exception {
        if (index == null || !mindDir.equals(indexDir)) {
            if (index != null) index.close();
            index = MemoryIndex.open(mindDir.resolve("memory.db"));
            indexDir = mindDir;
            Path j = file("journal");
            List<MemoryIndex.Entry> all = new ArrayList<>();
            if (Files.exists(j)) for (String raw : entries(read(j))) all.add(parse(raw));
            if (index.sync(all)) Log.rawInfo("[CONTEXT] memory index rebuilt from Journal.md (" + all.size() + " entries)");
        }
        return index;
    }

    /** "- [ts] kind — text\n  more" → Entry(ts, kind, "text\nmore"). */
    static MemoryIndex.Entry parse(String raw) {
        var m = ENTRY.matcher(raw);
        if (!m.matches()) return new MemoryIndex.Entry("", "nota", raw);
        return new MemoryIndex.Entry(m.group(1), m.group(2), m.group(3).replace("\n  ", "\n"));
    }

    /** How many journal entries the current summary covers (0 without one). */
    static int covered() throws Exception {
        Path f = file("summary");
        if (!Files.exists(f)) return 0;
        String first = read(f).lines().findFirst().orElse("");
        if (!first.startsWith(COVERS_MARK)) return 0;
        return Integer.parseInt(first.substring(COVERS_MARK.length()).split(" ")[0]);
    }

    static String scope(JsonNode in) {
        String scope = in.path("scope").asText("").strip().toLowerCase(Locale.ROOT);
        if (!SCOPES.contains(scope)) throw new IllegalArgumentException("scope must be one of " + SCOPES);
        return scope;
    }

    static Path file(String scope) {
        return mindDir.resolve(Character.toUpperCase(scope.charAt(0)) + scope.substring(1) + ".md");
    }

    static String template(String scope) throws Exception {
        Path t = templatesDir.resolve(file(scope).getFileName());
        return Files.exists(t) ? read(t) : "";
    }

    /** Journal entries: each starts with "- [" at the start of a line; continuation lines are indented. */
    static List<String> entries(String journal) {
        List<String> list = new ArrayList<>();
        StringBuilder cur = null;
        for (String line : journal.split("\n", -1)) {
            if (line.startsWith(ENTRY_PREFIX)) {
                if (cur != null) list.add(cur.toString());
                cur = new StringBuilder(line);
            } else if (cur != null && line.startsWith("  ")) {
                cur.append("\n").append(line);
            }
        }
        if (cur != null) list.add(cur.toString());
        return list;
    }

    static String withoutMarks(String soul) {
        return soul.lines().filter(l -> !l.startsWith(RATIFIED_MARK) && !l.startsWith(COVERS_MARK)
                                        && !l.startsWith("<!-- draft"))
                   .reduce((a, b) -> a + "\n" + b).orElse("").strip();
    }

    static String read(Path f) throws Exception { return Files.readString(f); }

    /** Write via a temp file + atomic move, so a reader never sees half a file. */
    static void write(Path f, String text) throws Exception {
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        Files.writeString(tmp, text);
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static JsonNode input(KernelEvent e) throws Exception {
        JsonNode p = KernelEvent.MAPPER.readTree(e.payload());
        return p.has("input") ? p.get("input") : p;
    }

    static void reply(String type, KernelEvent origin, Object payload, OutputStream out) throws Exception {
        PluginBase.publish(KernelEvent.withCorrelation(type, KernelEvent.MAPPER.writeValueAsString(payload),
                SOURCE_ID, origin.correlationId(), origin.sessionId()), out);
    }
}
