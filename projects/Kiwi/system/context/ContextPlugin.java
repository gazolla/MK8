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
 *   context.save   {scope, content, version?, kind?, ref?, ratified?}
 *                                              → soul/user/goal/summary: replace the file — only
 *                                                with the version that load returned (an edit
 *                                                made in between is never overwritten);
 *                                                journal: append one dated entry (append-only;
 *                                                with ref, one kind+ref is recorded once)
 *   context.search {query, k?, kind?}          → the k journal entries most relevant to query
 *                                                (FTS5 index, see MemoryIndex); with kind, only
 *                                                that kind, topped up with its latest entries
 *   context.goal.status {status}               → pause/resume/finish the goal (ativo|pausado|concluido)
 *   context.goal.archive {}                    → a concluded goal: Goal.md and Summary.md move to
 *                                                mind/arquivo/<date>-<Pasta>/; the journal stays
 *
 * The journal grows forever, so nobody reads it whole: the steward works from the summary
 * (Summary.md — its own condensed reflection, size-capped), the last few entries and a search.
 * That keeps what goes into an LLM call bounded however long the journal gets.
 *
 * Rules (from docs/steward-design.md §2):
 *   - each scope has its writers (plugin.json "context.owners"; the caller is event.source());
 *   - Soul.md is the constitution: it is only saved with ratified:true, which the assistant
 *     may set only after the user explicitly approved the text;
 *   - the journal is never rewritten and never loaded whole; the summary is capped in size;
 *   - the goal's "Status:" line (ativo/pausado) is the owner's on/off switch: once set, a goal
 *     save never changes it; only context.goal.status does, and only for "statusOwners".
 */
public class ContextPlugin {

    static final String SOURCE_ID = "context";
    static final List<String> SCOPES = List.of("soul", "user", "goal", "journal", "summary");
    static final String RATIFIED_MARK = "<!-- ratified: ";
    static final String ENTRY_PREFIX  = "- [";
    static final String COVERS_MARK   = "<!-- covers: ";
    // The Soul template's version ("<!-- soul-template: 2 -->"). A ratified Soul is stamped with the
    // version it was ratified against, so status can say the template has rules not yet reviewed.
    static final String TEMPLATE_MARK = "<!-- soul-template: ";
    static final java.util.regex.Pattern TEMPLATE_VERSION =
            java.util.regex.Pattern.compile("<!-- soul-template: (\\d+) -->");
    // Goal.md's "Status:" line says whether there is a goal to pursue ("Status: ativo"/"active").
    static final java.util.regex.Pattern ACTIVE_GOAL = java.util.regex.Pattern.compile(
            "(?im)^\\s*status:\\s*(ativo|active)\\b");
    // Goal.md's "Próximo ciclo:" line: when the work wants to wake next (local time, AAAA-MM-DDTHH:MM).
    static final java.util.regex.Pattern NEXT_CYCLE = java.util.regex.Pattern.compile(
            "(?im)^[ \\t]*(?:pr[oó]ximo ciclo|next cycle):[ \\t]*(.*)$");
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
    static volatile Set<String> statusOwners = Set.of();
    static final List<String> SWITCH_STATES = List.of("ativo", "pausado", "concluido");
    static final java.util.regex.Pattern STATUS_LINE = java.util.regex.Pattern.compile("(?im)^[ \\t]*status:[ \\t]*(.*)$");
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
        Set<String> so = new HashSet<>();
        cfg.path("statusOwners").forEach(v -> so.add(v.asText()));
        statusOwners = Set.copyOf(so);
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
                case "capability.context.goal.status" -> goalStatus(event.source(), input(event));
                case "capability.context.goal.archive" -> archive(event.source());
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
            if (scope.equals("soul")) {
                boolean ratified = Files.exists(f) && read(f).startsWith(RATIFIED_MARK);
                e.put("ratified", ratified);
                // The template gained rules the owner has not reviewed: offered, never applied alone.
                e.put("templateNewer", ratified && soulTemplateVersion(template("soul")) > soulTemplateVersion(read(f)));
                if (ratified) e.put("version", soulTemplateVersion(read(f)));   // which template the owner reviewed
            }
            if (scope.equals("goal")) {
                e.put("active", Files.exists(f) && ACTIVE_GOAL.matcher(read(f)).find());
                if (Files.exists(f)) e.put("status", statusLine(read(f)));
                var next = Files.exists(f) ? nextCycle(read(f)) : null;
                if (next != null) e.put("nextCycle", next.toString());   // absent or invalid: no field
            }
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
        if (in.path("template").asBoolean(false)) {           // the template itself, e.g. to review new rules
            r.put("template", true);
            r.put("content", template(scope));
            return r;
        }
        if (!Files.exists(f)) {
            r.put("exists", false);
            r.put("template", true);
            r.put("content", template(scope));
            if (!scope.equals("journal")) r.put("version", NEW_VERSION);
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
            r.put("version", version(f));
        }
        return r;
    }

    static String save(String caller, JsonNode in) throws Exception {
        String scope = scope(in);
        Set<String> allowed = owners.getOrDefault(scope, Set.of());
        if (!allowed.contains(caller))
            throw new IllegalStateException(scope + " can only be written by " + allowed + ", not by " + caller);
        String text = in.path("content").asText("").strip();
        if (text.isEmpty()) throw new IllegalArgumentException("content is required");

        synchronized (LOCK) {
            Files.createDirectories(mindDir);
            Path f = file(scope);
            String now = LocalDateTime.now().format(TS);
            String content = text;
            if (!scope.equals("journal")) {
                // Optimistic concurrency: a whole-file save must carry the version it was based on,
                // so an edit made in between (by the owner, or another turn) is never overwritten.
                String expected = in.path("version").asText("");
                if (!version(f).equals(expected))
                    throw new IllegalStateException(scope + " changed since you loaded it, or no version was given:"
                            + " context_load it again, keep the other changes, and save with the version you get");
            }
            if (scope.equals("goal") && Files.exists(f) && !statusLine(read(f)).equals(statusLine(content))
                    && SWITCH_STATES.contains(statusLine(read(f))))
                throw new IllegalStateException("the goal's Status line is the owner's on/off switch: keep it as \""
                        + statusLine(read(f)) + "\" (only context.goal.status, on the owner's request, changes it)");
            switch (scope) {
                case "journal" -> {
                    String kind = in.path("kind").asText("nota").strip().replaceAll("\\s+", "-");
                    if (kind.isEmpty()) kind = "nota";
                    // ref (e.g. a workflow id) makes the entry idempotent: one kind+ref is recorded once.
                    String ref = in.path("ref").asText("").strip();
                    if (!ref.isEmpty()) {
                        if (Files.exists(f))
                            for (String e : entries(read(f))) {
                                MemoryIndex.Entry pe = parse(e);
                                if (pe.kind().equals(kind) && pe.content().contains(ref))
                                    return "already recorded: " + kind + " for " + ref;
                            }
                        if (!content.contains(ref)) content = content + " (ref " + ref + ")";
                    }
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
                    write(f, RATIFIED_MARK + now + " -->\n" + TEMPLATE_MARK + soulTemplateVersion(template("soul"))
                            + " -->\n" + withoutMarks(content) + "\n");
                }
                default -> write(f, content + "\n");
            }
            Log.rawInfo("[CONTEXT] " + caller + " saved " + scope);
            return scope + " saved";
        }
    }

    /**
     * context.goal.status {status: ativo|pausado} — the goal's on/off switch, kept apart from the
     * goal's content: the agent that pursues the goal can write the goal but never flip its own
     * switch (it could re-enable itself). Only "context.statusOwners" (the assistant, acting on
     * what the owner says) may call it.
     */
    static String goalStatus(String caller, JsonNode in) throws Exception {
        if (!statusOwners.contains(caller))
            throw new IllegalStateException("the goal can only be paused or resumed by " + statusOwners + ", not by " + caller);
        String status = in.path("status").asText("").strip().toLowerCase(Locale.ROOT);
        if (!SWITCH_STATES.contains(status)) throw new IllegalArgumentException("status must be one of " + SWITCH_STATES);
        synchronized (LOCK) {
            Path f = file("goal");
            if (!Files.exists(f)) throw new IllegalStateException("there is no goal yet");
            String goal = read(f);
            var m = STATUS_LINE.matcher(goal);
            String updated = m.find() ? goal.substring(0, m.start()) + "Status: " + status + goal.substring(m.end())
                                      : "Status: " + status + "\n" + goal;
            write(f, updated);
            Log.rawInfo("[CONTEXT] " + caller + " set the goal status to " + status);
            return "goal " + status;
        }
    }

    /**
     * context.goal.archive {} — closes a concluded goal (Status: concluido, set by the owner's
     * switch): Goal.md and Summary.md move to mind/arquivo/<date>-<Pasta>/, so the next goal
     * starts from the template. The journal is not archived: it stays one and searchable, and the
     * new summary starts after its last entry, pointing at the archive.
     */
    static Map<String, Object> archive(String caller) throws Exception {
        if (!owners.getOrDefault("goal", Set.of()).contains(caller))
            throw new IllegalStateException("the goal can only be archived by " + owners.get("goal") + ", not by " + caller);
        synchronized (LOCK) {
            Path goal = file("goal");
            if (!Files.exists(goal)) throw new IllegalStateException("there is no goal to archive");
            if (!statusLine(read(goal)).equals("concluido"))
                throw new IllegalStateException("only a concluded goal is archived (Status: concluido, set by the owner)");
            var m = java.util.regex.Pattern.compile("(?im)^[ \t]*pasta:[ \t]*(.*)$").matcher(read(goal));
            String slug = (m.find() ? m.group(1) : "").strip().toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9-]+", "-").replaceAll("^-+|-+$", "");
            String base = java.time.LocalDate.now() + "-" + (slug.isEmpty() ? "objetivo" : slug);
            Path dir = mindDir.resolve("arquivo").resolve(base);
            for (int i = 2; Files.exists(dir); i++) dir = mindDir.resolve("arquivo").resolve(base + "-" + i);
            Files.createDirectories(dir);
            List<String> moved = new ArrayList<>();
            for (String scope : List.of("goal", "summary")) {
                Path f = file(scope);
                if (!Files.exists(f)) continue;
                Files.move(f, dir.resolve(f.getFileName()), StandardCopyOption.ATOMIC_MOVE);
                moved.add(f.getFileName().toString());
            }
            String where = mindDir.relativize(dir).toString().replace('\\', '/');
            int covers = Files.exists(file("journal")) ? entries(read(file("journal"))).size() : 0;
            write(file("summary"), COVERS_MARK + covers + " entries -->\nObjetivo anterior arquivado em " + where
                    + "/. Seus aprendizados continuam no diário: busque-os com context_search.\n");
            Log.rawInfo("[CONTEXT] " + caller + " archived the goal to " + where);
            return Map.of("archived", where, "files", moved);
        }
    }

    static Map<String, Object> search(JsonNode in) throws Exception {
        String query = in.path("query").asText("").strip();
        String kind  = in.path("kind").asText("").strip();
        if (query.isEmpty() && kind.isEmpty()) throw new IllegalArgumentException("query (or kind) is required");
        int k = Math.max(1, Math.min(20, in.path("k").asInt(searchK)));
        synchronized (LOCK) {
            List<Map<String, String>> matches = new ArrayList<>();
            for (MemoryIndex.Entry e : index().search(query, k, kind))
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

    /** The goal's "Próximo ciclo:" time; null when the line is absent, empty or not a date-time. */
    static java.time.LocalDateTime nextCycle(String goal) {
        var m = NEXT_CYCLE.matcher(goal);
        if (!m.find()) return null;
        String v = m.group(1).strip().replaceFirst(" ", "T");
        try { return java.time.LocalDateTime.parse(v); } catch (Exception e) { return null; }
    }

    /** The soul-template version a text carries; a text without the mark is version 1. */
    static int soulTemplateVersion(String text) {
        var m = TEMPLATE_VERSION.matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : 1;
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
                                        && !l.startsWith("<!-- draft") && !l.startsWith(TEMPLATE_MARK))
                   .reduce((a, b) -> a + "\n" + b).orElse("").strip();
    }

    static String read(Path f) throws Exception { return Files.readString(f); }

    static final String NEW_VERSION = "new";

    /** Short content hash of a file; "new" when it does not exist yet. */
    static String version(Path f) throws Exception {
        if (!Files.exists(f)) return NEW_VERSION;
        byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f));
        return java.util.HexFormat.of().formatHex(h, 0, 6);
    }

    /** The value of the goal's "Status:" line, lower-cased ("" when there is none). */
    static String statusLine(String goal) {
        var m = STATUS_LINE.matcher(goal);
        return m.find() ? m.group(1).strip().toLowerCase(Locale.ROOT) : "";
    }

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
