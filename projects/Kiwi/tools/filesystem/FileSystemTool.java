///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/Workspace.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * FileSystemTool — file operations for Kiwi agents.
 *
 * Trigger event: capability.tool.filesystem.op
 * Input:  {"name": "tool.filesystem.op", "input": {"op": "read|write|ls|exists", "path": "...", "content": "..."}}
 * Result: {"result": <string or list>}
 *
 * Access model:
 *   - READS span the entire MK8 repository (kernel/ source, docs/, every project, an agent's own
 *     skill files and refs/). This lets agents introspect the real system instead of relying on
 *     hardcoded knowledge — e.g. the coder can read kernel/interceptors/plugin/PluginConfig.java to
 *     learn the actual config API. Reads may use absolute paths (inside the repo) or relative paths
 *     (resolved against the MK8 root, then the Kiwi project root). Runtime state is excluded:
 *     mind/, data/ (except data/proposals/), logs/, scratch/, .git and .env files.
 *   - WRITES/deletes remain sandboxed to workspace/ (path traversal blocked).
 *
 * Workspace per agent: a caller listed in this plugin's {@code workspace.isolated} (e.g. the
 * steward) never writes the owner's workspace. Its writes, appends, touches and deletes land in
 * its own scratch, {@code scratch/<agent>/}; its reads see that scratch over the owner's workspace
 * (an append to an owner file first copies it into the scratch). The caller is the invoke's
 * {@code onBehalfOf} (set by the workflow engine for a DAG task: the DAG's submitter) or else its
 * source. Scratch writes are not announced (no delivery to interfaces).
 *
 * tool.workspace.promote {path, agent?, target?, overwrite?} is the deliberate merge: it copies a
 * scratch file into the owner's workspace, removes it from the scratch and announces it. An
 * isolated agent may promote only its own files and only from a DAG (the budget keeps this
 * capability off its allow-list, so the owner approves that DAG); anyone else names the agent.
 */
public class FileSystemTool {

    static Path WORKSPACE          = Workspace.ROOT;
    static final Path PROJECT_ROOT = Workspace.PROJECT_ROOT;   // projects/Kiwi — relative-read base #2 + ls "."
    static final Path MK8_ROOT     = Workspace.MK8_ROOT;        // repo root — read scope spans all of MK8

    static final String CAP_OP      = "capability.tool.filesystem.op";
    static final String CAP_PROMOTE = "capability.tool.workspace.promote";
    static final java.util.regex.Pattern AGENT_ID = java.util.regex.Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");

    /** Root of the per-agent scratches (scratch/<agent>/); MK8_SCRATCH_DIR overrides. */
    static Path SCRATCH = Optional.ofNullable(System.getenv("MK8_SCRATCH_DIR")).filter(v -> !v.isBlank())
            .map(v -> Path.of(v).toAbsolutePath().normalize()).orElse(PROJECT_ROOT.resolve("scratch").normalize());
    /** Agents whose writes go to their scratch (this plugin's workspace.isolated). */
    static Set<String> ISOLATED = Set.of();



    public static void main(String[] args) throws Exception {
        Files.createDirectories(WORKSPACE);
        ISOLATED = isolatedFrom(PluginConfig.load("plugin.json").raw());
        System.out.println("[TOOL-FILESYSTEM] Starting. Workspace: " + WORKSPACE + " — isolated agents " + ISOLATED + " write to " + SCRATCH);
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, FileSystemTool::handle);
    }

    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);

        if (!CAP_OP.equals(event.type()) && !CAP_PROMOTE.equals(event.type())) return;

        try {
            JsonNode payload = KernelEvent.MAPPER.readTree(event.payload());
            JsonNode input   = payload.has("input") ? payload.get("input") : KernelEvent.MAPPER.createObjectNode();
            String op        = input.has("op")   ? input.get("op").asText()   : "";
            String pathStr   = input.has("path") ? input.get("path").asText() : "";
            String caller    = Optional.ofNullable(payload.path("onBehalfOf").asText(null)).filter(c -> !c.isBlank())
                    .orElse(event.source());

            if (CAP_PROMOTE.equals(event.type())) {
                Path promoted = promote(caller, payload.has("workflowId"), input);
                reply(event, "capability.result", Map.of("result", "promoted to workspace/" + WORKSPACE.relativize(promoted)
                        .toString().replace('\\', '/')), out);
                Workspace.announce(promoted, event, "tool-filesystem", out);
                log("promote " + promoted + " for " + caller, out);
                return;
            }
            if (op.equals("read") && input.path("withVersion").asBoolean(false)) {   // for a safe edit (C2)
                Path target = isolated(caller) ? visibleTo(caller, pathStr) : resolveReadable(pathStr);
                reply(event, "capability.result", Map.of("result", readPath(target, pathStr),
                        "version", Workspace.version(target)), out);
                log("op=read path=" + pathStr + " withVersion", out);
                return;
            }
            if (isolated(caller)) {
                String r = isolatedOp(caller, op, pathStr, input.path("content").asText(""), input.path("version").asText(""));
                reply(event, "capability.result", Map.of("result", r), out);
                log("op=" + op + " path=" + pathStr + " scratch=" + caller, out);
                return;
            }

            String resultValue = switch (op) {
                case "read"   -> opRead(pathStr);
                case "write"  -> opWrite(pathStr, input.has("content") ? input.get("content").asText() : "",
                        input.path("version").asText(""));
                case "append" -> opAppend(pathStr, input.has("content") ? input.get("content").asText() : "");
                case "ls"     -> opLs(pathStr);
                case "exists" -> opExists(pathStr);
                case "delete" -> opDelete(pathStr);
                case "touch"  -> opTouch(pathStr);
                case "pending" -> KernelEvent.MAPPER.writeValueAsString(pending());
                default       -> throw new IllegalArgumentException("Unknown op: " + op);
            };

            String result = KernelEvent.MAPPER.writeValueAsString(Map.of("result", resultValue));
            PluginBase.publish(
                    KernelEvent.withCorrelation("capability.result", result, "tool-filesystem",
                            event.correlationId(), event.sessionId()),
                    out);
            // Produced files are announced on the bus; interfaces decide whether to deliver them.
            if (op.equals("write") || op.equals("append") || op.equals("touch"))
                Workspace.announce(resolve(pathStr), event, "tool-filesystem", out);
            log("op=" + op + " path=" + pathStr, out);

        } catch (Exception e) {
            String errPayload = KernelEvent.MAPPER.writeValueAsString(Map.of("reason", String.valueOf(e.getMessage())));
            PluginBase.publish(
                    KernelEvent.withCorrelation("capability.error", errPayload, "tool-filesystem",
                            event.correlationId(), event.sessionId()),
                    out);
            log("ERROR: " + e.getMessage(), out);
        }
    }

    static void reply(KernelEvent event, String type, Map<String, ?> body, OutputStream out) throws Exception {
        PluginBase.publish(KernelEvent.withCorrelation(type, KernelEvent.MAPPER.writeValueAsString(body),
                "tool-filesystem", event.correlationId(), event.sessionId()), out);
    }

    // ── Workspace per agent ───────────────────────────────────────────────────

    static Set<String> isolatedFrom(JsonNode cfg) {
        Set<String> s = new TreeSet<>();
        for (JsonNode n : cfg.path("workspace").path("isolated")) if (AGENT_ID.matcher(n.asText()).matches()) s.add(n.asText());
        return Set.copyOf(s);
    }

    static boolean isolated(String caller) { return caller != null && ISOLATED.contains(caller); }

    static Path scratchOf(String agent) {
        if (agent == null || !AGENT_ID.matcher(agent).matches()) throw new IllegalArgumentException("invalid agent id: " + agent);
        return SCRATCH.resolve(agent).normalize();
    }

    /** The workspace-relative form of a path ("workspace/" prefix and leading slashes dropped). */
    static String rel(String pathStr) {
        if (pathStr == null) return "";
        String r = pathStr.replace('\\', '/').strip();
        while (r.startsWith("./")) r = r.substring(2);
        if (r.startsWith("workspace/")) r = r.substring("workspace/".length());
        else if (r.equals("workspace")) r = "";
        while (r.startsWith("/")) r = r.substring(1);
        return r;
    }

    static Path within(Path root, String rel) {
        try {
            return SafePath.resolveWithin(root, rel);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * An op by an isolated agent: writes go to its scratch, reads see the scratch over the owner's
     * workspace. A path outside the workspace (e.g. kernel/…) is still readable as for anyone.
     */
    static String isolatedOp(String agent, String op, String pathStr, String content, String version) throws IOException {
        Path mine = scratchOf(agent);
        String r = rel(pathStr);
        String norm = pathStr.replace('\\', '/').strip();
        boolean workspacePath = norm.isEmpty() || norm.equals("workspace") || norm.startsWith("workspace/");
        Path own = within(mine, r), owners = within(WORKSPACE, r);
        String where = " in your scratch (scratch/" + agent + "); the owner's workspace is unchanged until a "
                + "tool.workspace.promote DAG is approved";
        switch (op) {
            case "write" -> {
                if (r.isEmpty()) throw new IllegalArgumentException("Path is required");
                synchronized (Workspace.lockOf(own)) {             // the version is of the file it read: its own, else the owner's
                    checkVersion(Files.exists(own) ? own : owners, version, pathStr);
                    Workspace.writeAtomic(own, content);
                    return "written " + content.length() + " chars to " + r + " (version " + Workspace.version(own) + ")" + where;
                }
            }
            case "append" -> {
                synchronized (Workspace.lockOf(own)) {
                    if (!Files.exists(own)) {
                        if (!Files.isRegularFile(owners)) throw new IOException("File not found (use op:write to create): " + pathStr);
                        Files.createDirectories(own.getParent());
                        Files.copy(owners, own);                        // copy-on-write
                    }
                    Files.writeString(own, content, java.nio.file.StandardOpenOption.APPEND);
                }
                return "appended " + content.length() + " chars to " + r + where;
            }
            case "touch" -> {
                if (!Files.exists(own)) throw new IOException("File not found in your scratch: " + pathStr);
                Files.setLastModifiedTime(own, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
                return "touched " + r + where;
            }
            case "delete" -> {
                if (!Files.isRegularFile(own))
                    throw new IOException(Files.exists(owners) ? "Not in your scratch: " + pathStr
                            + " is the owner's file; you cannot delete it" : "File not found: " + pathStr);
                Files.delete(own);
                return "deleted " + r + " from your scratch";
            }
            case "read", "exists" -> {
                Path found = Files.exists(own) ? own : null;
                if (found == null && workspacePath) found = owners;
                if (found == null) {                                      // repo-wide read, as for anyone
                    return op.equals("read") ? opRead(pathStr) : opExists(pathStr);
                }
                return op.equals("read") ? readPath(found, pathStr) : String.valueOf(Files.exists(found));
            }
            case "ls" -> {
                if (!workspacePath && !Files.isDirectory(own)) return opLs(pathStr);
                Set<String> entries = new TreeSet<>();
                for (Path dir : List.of(own, owners))
                    if (Files.isDirectory(dir)) try (var st = Files.list(dir)) {
                        st.forEach(p -> entries.add(p.getFileName() + (Files.isDirectory(p) ? "/" : "")));
                    }
                if (entries.isEmpty() && !Files.isDirectory(own) && !Files.isDirectory(owners))
                    throw new IOException("Not a directory: " + pathStr);
                return KernelEvent.MAPPER.writeValueAsString(entries);
            }
            case "pending" -> { return KernelEvent.MAPPER.writeValueAsString(pending().getOrDefault(agent, List.of())); }
            default -> throw new IllegalArgumentException("Unknown op: " + op);
        }
    }

    /** The file an isolated agent's read sees: its scratch copy, else the owner's workspace file, else the repo. */
    static Path visibleTo(String agent, String pathStr) throws IOException {
        String r = rel(pathStr), norm = pathStr.replace('\\', '/').strip();
        Path own = within(scratchOf(agent), r);
        if (Files.exists(own)) return own;
        boolean workspacePath = norm.isEmpty() || norm.equals("workspace") || norm.startsWith("workspace/");
        return workspacePath ? within(WORKSPACE, r) : resolveReadable(pathStr);
    }

    /**
     * Copies scratch/<agent>/<path> to workspace/<target or path> and removes the scratch copy.
     * An isolated caller promotes only its own files and only from a DAG; others name the agent.
     */
    static Path promote(String caller, boolean fromDag, JsonNode input) throws IOException {
        String agent;
        if (isolated(caller)) {
            if (!fromDag) throw new SecurityException("promoting to the owner's workspace needs the owner's approval: "
                    + "ask budget_approval_request for a DAG with this tool.workspace.promote task, then submit it");
            agent = caller;
        } else {
            agent = input.path("agent").asText("");
            if (agent.isBlank()) throw new IllegalArgumentException("agent is required: whose scratch to promote from");
        }
        String r = rel(input.path("path").asText(""));
        if (r.isEmpty()) throw new IllegalArgumentException("path is required");
        Path from = within(scratchOf(agent), r);
        if (!Files.isRegularFile(from)) throw new IOException("Not in scratch/" + agent + ": " + r);
        String t = rel(input.path("target").asText(r));
        Path to = within(WORKSPACE, t.isEmpty() ? r : t);
        if (Files.exists(to) && !input.path("overwrite").asBoolean(false))
            throw new IOException("workspace/" + WORKSPACE.relativize(to).toString().replace('\\', '/')
                    + " already exists: promote under another target name (overwriting needs overwrite=true)");
        synchronized (Workspace.lockOf(to)) {
            Workspace.copyAtomic(from, to);                         // a reader never sees half the promoted file
        }
        Files.delete(from);
        return to;
    }

    /** What each agent has in its scratch, waiting to be promoted (relative paths). */
    static Map<String, List<String>> pending() throws IOException {
        Map<String, List<String>> out = new TreeMap<>();
        if (!Files.isDirectory(SCRATCH)) return out;
        try (var agents = Files.list(SCRATCH)) {
            for (Path a : agents.filter(Files::isDirectory).toList()) try (var files = Files.walk(a)) {
                List<String> l = files.filter(Files::isRegularFile).map(f -> a.relativize(f).toString().replace('\\', '/')).sorted().toList();
                if (!l.isEmpty()) out.put(a.getFileName().toString(), l);
            }
        }
        return out;
    }

    // ── Operations ────────────────────────────────────────────────────────────

    static String opRead(String pathStr) throws IOException {
        return readPath(resolveReadable(pathStr), pathStr);
    }

    static String readPath(Path target, String pathStr) throws IOException {
        if (!Files.exists(target)) throw new IOException("File not found: " + pathStr);
        String fname = target.getFileName().toString().toLowerCase();
        if (isBinaryExtension(fname)) {
            long size = Files.size(target);
            return "[Binary File: " + target.getFileName().toString() + ", Size: " + size + " bytes]";
        }
        return Files.readString(target);
    }

    static String opWrite(String pathStr, String content) throws IOException { return opWrite(pathStr, content, ""); }

    /**
     * Writes the whole file. With {@code version} (from a read withVersion), the write happens only
     * if the file is still that version — compared and written under the file's lock, as one step —
     * so two editors never lose each other's changes in silence. Without it: last write wins, as before.
     */
    static String opWrite(String pathStr, String content, String version) throws IOException {
        Path target = resolve(pathStr);
        String fname = target.getFileName().toString().toLowerCase();
        if (isBinaryExtension(fname) && isUrl(content)) {
            throw new IllegalArgumentException(
                    "Cannot write a URL string to '" + pathStr + "'. " +
                    "To download binary files (images, PDFs), use tool.browser.fetch with op:download.");
        }
        synchronized (Workspace.lockOf(target)) {
            checkVersion(target, version, pathStr);
            Workspace.writeAtomic(target, content);
            return "written " + content.length() + " chars to " + pathStr + " (version " + Workspace.version(target) + ")";
        }
    }

    /** Refuses a write made from an old read; a blank version means "not asked". Call under the file's lock. */
    static void checkVersion(Path file, String version, String pathStr) throws IOException {
        if (version == null || version.isBlank()) return;
        String now = Workspace.version(file);
        if (!now.equals(version.strip()))
            throw new IllegalStateException(pathStr + " changed since you read it (version " + version.strip() + ", now " + now
                    + "): read it again with withVersion=true, keep the other changes, and write with the version you get");
    }

    static boolean isBinaryExtension(String filename) {
        return filename.endsWith(".jpg") || filename.endsWith(".jpeg") || filename.endsWith(".png")
            || filename.endsWith(".gif") || filename.endsWith(".webp") || filename.endsWith(".pdf")
            || filename.endsWith(".zip") || filename.endsWith(".mp4") || filename.endsWith(".mp3")
            || filename.endsWith(".bin");
    }

    static boolean isUrl(String content) {
        String s = content == null ? "" : content.strip();
        return (s.startsWith("http://") || s.startsWith("https://"))
                && !s.contains("\n") && s.length() < 2048;
    }

    static String opAppend(String pathStr, String content) throws IOException {
        Path target = resolve(pathStr);
        Files.createDirectories(target.getParent());          // a missing file is created, like any append
        synchronized (Workspace.lockOf(target)) {             // appends never interleave
            Files.writeString(target, content, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        }
        return "appended " + content.length() + " chars to " + pathStr;
    }

    static String opLs(String pathStr) throws IOException {
        Path target;
        if (pathStr.isBlank()) {
            target = WORKSPACE;
        } else if (".".equals(pathStr) || "/".equals(pathStr)) {
            target = PROJECT_ROOT;
        } else {
            target = resolveReadable(pathStr);
        }
        if (!Files.isDirectory(target)) throw new IOException("Not a directory: " + pathStr);
        try (var st = Files.list(target)) {
            List<String> entries = st.map(p -> p.getFileName().toString() + (Files.isDirectory(p) ? "/" : ""))
                    .sorted()
                    .collect(Collectors.toList());
            return KernelEvent.MAPPER.writeValueAsString(entries);
        }
    }

    static String opExists(String pathStr) throws IOException {
        return String.valueOf(Files.exists(resolveReadable(pathStr)));
    }

    static String opDelete(String pathStr) throws IOException {
        Path target = resolve(pathStr);
        if (!Files.exists(target)) throw new IOException("File not found: " + pathStr);
        if (Files.isDirectory(target)) throw new IOException("Cannot delete directory: " + pathStr);
        Files.delete(target);
        return "deleted " + pathStr;
    }

    /**
     * Touches a workspace file — updates its last-modified time to now.
     * Like write/append, a touch publishes workspace.file.updated; an interface such as
     * Telegram delivers the announced files to the user when the request is answered.
     */
    static String opTouch(String pathStr) throws IOException {
        Path target = resolve(pathStr);
        if (!Files.exists(target)) throw new IOException("File not found: " + pathStr);
        Files.setLastModifiedTime(target,
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
        return "touched " + pathStr;
    }

    // ── Path safety ───────────────────────────────────────────────────────────

    /**
     * Resolves a path for READ-ONLY operations. Read scope is the entire MK8 repository.
     *   - "workspace/…"   → the workspace sandbox.
     *   - absolute path    → allowed iff it stays inside MK8_ROOT.
     *   - relative path    → resolved against MK8_ROOT first (kernel/, docs/, projects/…), then the
     *                        Kiwi project root (agents/, tools/, system/…).
     * Traversal outside MK8_ROOT is strictly blocked.
     */
    static Path resolveReadable(String pathStr) {
        if (pathStr == null || pathStr.isBlank()) throw new IllegalArgumentException("Path is required");
        String normSlash = pathStr.replace('\\', '/');
        if (normSlash.startsWith("workspace/") || normSlash.equals("workspace")) {
            return resolve(pathStr);
        }

        try {
            Path mk8Real = SafePath.toRealOrNormalized(MK8_ROOT);
            Path projReal = SafePath.toRealOrNormalized(PROJECT_ROOT);

            Path p = Path.of(pathStr);
            if (p.isAbsolute()) {
                Path n = SafePath.toRealOrNormalized(p);
                if (n.startsWith(mk8Real)) return requireNotPrivate(n, pathStr);
                throw new SecurityException("Read blocked outside MK8 root: " + pathStr);
            }

            Path rMk8 = SafePath.resolveWithin(mk8Real, pathStr);
            if (Files.exists(rMk8)) return requireNotPrivate(rMk8, pathStr);

            Path rProj = SafePath.resolveWithin(projReal, pathStr);
            if (rProj.startsWith(mk8Real) && Files.exists(rProj)) return requireNotPrivate(rProj, pathStr);

            // Not found under either root — return canonicalized MK8-root resolution so opRead raises a clear error.
            return requireNotPrivate(rMk8, pathStr);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * Runtime state inside the repository is not readable through this tool, whoever asks: the
     * identity files (mind/ — owned by context.*), data/ (sessions, budget, approvals, MCP server
     * config), logs/, the agents' scratches, .git and .env files. data/proposals/ stays readable:
     * the assistant and the steward show the owner a proposal's diff.
     */
    static Path requireNotPrivate(Path abs, String pathStr) {
        Path base;
        try {
            base = SafePath.toRealOrNormalized(MK8_ROOT);
        } catch (IOException e) {
            base = MK8_ROOT;
        }
        Path rel = base.relativize(abs);
        for (int i = 0; i < rel.getNameCount(); i++) {
            String s = rel.getName(i).toString().toLowerCase(Locale.ROOT);
            boolean proposals = s.equals("data") && i + 1 < rel.getNameCount()
                    && rel.getName(i + 1).toString().equalsIgnoreCase("proposals");
            if ((s.equals("data") && !proposals) || s.equals("mind") || s.equals("logs") || s.equals("scratch")
                    || s.equals(".git") || s.startsWith(".env"))
                throw new SecurityException("Read blocked: " + pathStr + " is private runtime state ("
                        + s + "/); identity files are read through context.*");
        }
        return abs;
    }

    /** Resolves a path strictly within WORKSPACE — used for write and delete. */
    static Path resolve(String pathStr) {
        if (pathStr == null || pathStr.isBlank()) throw new IllegalArgumentException("Path is required");
        // Strip leading "workspace/" prefix — LLMs often include it, causing workspace/workspace nesting
        String rel = pathStr;
        String normSlash = rel.replace('\\', '/');
        if (normSlash.startsWith("workspace/")) rel = normSlash.substring("workspace/".length());
        else if (normSlash.equals("workspace"))  rel = "";
        try {
            return SafePath.resolveWithin(WORKSPACE, rel);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static void log(String msg, OutputStream out) {
        System.out.println("[TOOL-FILESYSTEM] " + msg);
    }
}
