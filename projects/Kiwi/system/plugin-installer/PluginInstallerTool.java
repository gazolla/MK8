///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../../../kernel/Jbang.java
//SOURCES ../../../../kernel/ProcessTree.java
//SOURCES ../../helpers/Workspace.java
//SOURCES ../../helpers/KernelClient.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * PluginInstallerTool — installs generated Kiwi plugins, transactionally.
 *
 * Capability: tool.plugin.install
 *   1. Validates name (^[a-z0-9][a-z0-9-]{1,48}$), javaFilePath (must stay inside workspace/),
 *      plugin.json (required fields + launch block) and javaCode (JBang header).
 *   2. Writes the plugin into a staging directory next to its destination
 *      (tools/_staging-<name>-<ts>/ — same depth, so relative //SOURCES resolve; the kernel scan
 *      ignores directories starting with "_").
 *   3. Builds it there with `jbang build`.
 *   4. type=tool → smoke gate on a REAL, isolated kernel (own socket, own catalog):
 *        minimal (always): the plugin starts and its capability shows up live;
 *        full (smokeTest given): the capability is invoked and must answer a valid result.
 *      skipSmokeTest=true + skipReason dispenses the gate.
 *   5. Promotes: an existing plugin is stopped (system.plugin.stop) and moved aside to
 *      _backup-<name>-<ts>/, the staging directory takes its place; any failure moves the
 *      backup back (rollback). Failure in steps 1–4 never touches the installed plugin.
 *   6. Deletes the workspace source file (javaFilePath) only after success, then publishes
 *      system.catalog.refresh → the kernel re-scans; on-demand plugins spawn on first use.
 *
 * NOT sandboxed to workspace/ — writes into the Kiwi project tree.
 * Marked internal:true — only visible to agents with seeInternalTools:true.
 */
public class PluginInstallerTool {

    static final Path KIWI_ROOT = Workspace.PROJECT_ROOT;
    static final Path MK8_ROOT  = Workspace.MK8_ROOT;

    static final Pattern NAME = Pattern.compile("^[a-z0-9][a-z0-9-]{1,48}$");

    static final int  SMOKE_TIMEOUT_SEC  = 25;      // plugin start + register (+ invoke)
    static final long SMOKE_KERNEL_MS    = 60_000;  // isolated kernel start (first run may compile it)

    /** One install request (the capability input, normalized). */
    record Request(String type, String name, String pluginJson, String javaCode, String javaFilePath,
                   String personaMd, boolean overwrite, JsonNode smokeTest, boolean skipSmokeTest,
                   String skipReason) {}

    public static void main(String[] args) throws Exception {
        log("Starting. Kiwi root: " + KIWI_ROOT, null);
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, PluginInstallerTool::handle);
    }

    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);

        if (!"capability.tool.plugin.install".equals(event.type())) return;

        try {
            JsonNode payload = KernelEvent.MAPPER.readTree(event.payload());
            JsonNode input   = payload.has("input") ? payload.get("input") : KernelEvent.MAPPER.createObjectNode();
            Request  req     = new Request(
                    input.path("type").asText("").trim(),
                    input.path("name").asText("").trim(),
                    input.path("pluginJson").asText("").trim(),
                    input.path("javaCode").asText("").trim(),
                    input.path("javaFilePath").asText("").trim(),
                    input.path("personaMd").asText("").trim(),
                    input.path("overwrite").asBoolean(false),
                    smokeTestOf(input.get("smokeTest")),
                    input.path("skipSmokeTest").asBoolean(false),
                    input.path("skipReason").asText("").trim());

            String result = install(KIWI_ROOT, MK8_ROOT, req, out);

            PluginBase.publish(
                KernelEvent.withCorrelation("capability.result",
                    KernelEvent.MAPPER.writeValueAsString(Map.of("result", result)),
                    "plugin-installer", event.correlationId(), event.sessionId()),
                out);
            // Kernel-owned event: PluginInterceptor re-scans, then announces system.catalog.ready,
            // on which agents and observers rebuild their view of the catalog.
            PluginBase.publish(
                KernelEvent.of("system.catalog.refresh",
                    KernelEvent.MAPPER.writeValueAsString(Map.of("name", req.name(), "type", req.type())),
                    "plugin-installer"),
                out);
            log("installed: " + result, out);

        } catch (Exception e) {
            PluginBase.publish(
                KernelEvent.withCorrelation("capability.error",
                    KernelEvent.MAPPER.writeValueAsString(Map.of("reason", String.valueOf(e.getMessage()))),
                    "plugin-installer", event.correlationId(), event.sessionId()),
                out);
            log("ERROR: " + e.getMessage(), out);
        }
    }

    /** smokeTest arrives as an object or — from LLM tool calls — as a JSON string. */
    static JsonNode smokeTestOf(JsonNode node) throws Exception {
        if (node == null || node.isNull()) return null;
        if (node.isTextual()) return node.asText().isBlank() ? null : KernelEvent.MAPPER.readTree(node.asText());
        return node;
    }

    // ── Install pipeline ──────────────────────────────────────────────────────

    /**
     * Installs {@code req} under {@code kiwiRoot}. Steps that can fail (validation, build, smoke)
     * run on a staging copy; the installed plugin is replaced only once they all passed.
     * {@code out} may be null (tests): then no stop request is published for a replaced plugin.
     */
    static String install(Path kiwiRoot, Path mk8Root, Request req, OutputStream out) throws Exception {
        // 1 — Validate everything before touching the disk
        if (req.type().isBlank())       throw new IllegalArgumentException("'type' is required");
        if (!NAME.matcher(req.name()).matches())
            throw new IllegalArgumentException("invalid name '" + req.name() + "' — use ^[a-z0-9][a-z0-9-]{1,48}$");
        if (req.pluginJson().isBlank()) throw new IllegalArgumentException("'pluginJson' is required");
        if (req.skipSmokeTest() && req.skipReason().isBlank())
            throw new IllegalArgumentException("skipSmokeTest requires a skipReason");

        Path   workspace = kiwiRoot.resolve("workspace").normalize();
        Path   srcFile   = null;
        String javaCode  = req.javaCode();
        if (!req.javaFilePath().isBlank()) {   // code handed over as a workspace file (preserves newlines)
            srcFile = workspace.resolve(req.javaFilePath()).normalize();
            if (!srcFile.startsWith(workspace))
                throw new SecurityException("javaFilePath must stay inside workspace/: " + req.javaFilePath());
            if (!Files.isRegularFile(srcFile))
                throw new IllegalArgumentException("javaFilePath not found: workspace/" + req.javaFilePath());
            javaCode = Files.readString(srcFile);
        }

        JsonNode pjNode   = parseAndValidatePluginJson(req.pluginJson());
        String   javaFile = null;
        if (!"agent".equals(req.type())) {
            if (javaCode.isBlank())
                throw new IllegalArgumentException("javaCode is required for type=" + req.type());
            javaCode = restoreNewlines(javaCode);
            javaCode = restoreQuotes(javaCode);
            javaCode = fixUnbalancedBraces(javaCode);
            javaCode = fixMissingImports(javaCode);
            javaCode = fixNonStaticFields(javaCode);
            javaCode = fixEventScoping(javaCode);
            if (!javaCode.startsWith("///usr/bin/env jbang"))
                throw new IllegalArgumentException("javaCode must start with JBang header (///usr/bin/env jbang)");
            javaFile = extractClassName(javaCode) + ".java";
        }

        Path destDir = resolveDestination(kiwiRoot, req.type(), req.name());
        if (Files.exists(destDir) && !req.overwrite())
            throw new IllegalStateException("Directory already exists: " + relative(kiwiRoot, destDir)
                + " — it is installed and was not replaced. Replacing it needs overwrite:true in the original"
                + " request; do not retry with overwrite on your own: report that the plugin already exists");

        // 2 — Stage next to the destination (same depth → relative //SOURCES keep resolving)
        String stamp   = req.name() + "-" + System.currentTimeMillis();
        Path   staging = destDir.resolveSibling("_staging-" + stamp);
        Files.createDirectories(staging);
        String smoke;
        try {
            int fileCount = writeFiles(staging, pjNode, javaFile, javaCode, req.personaMd());
            log("staged " + fileCount + " file(s) in " + relative(kiwiRoot, staging), out);

            // 3 — Build (agents use the shared Agent.java — nothing to build)
            if (javaFile != null) prebuild(staging, javaFile, out);

            // 4 — Smoke gate (tools only)
            smoke = !"tool".equals(req.type()) ? "smoke gate: not applicable to type=" + req.type()
                  : req.skipSmokeTest()        ? "smoke gate: skipped (" + req.skipReason() + ")"
                  : smokeGate(mk8Root, staging, pjNode, req.smokeTest(), out);

            // 5 — Promote atomically, with rollback
            promote(staging, destDir, "_backup-" + stamp, out);
        } catch (Exception e) {
            deleteDirectory(staging);
            throw e;
        }

        // 6 — Only now is the handed-over source no longer needed
        if (srcFile != null) Files.deleteIfExists(srcFile);

        return "installed " + relative(kiwiRoot, destDir) + " — " + smoke + " — available after catalog refresh";
    }

    static int writeFiles(Path dir, JsonNode pjNode, String javaFile, String javaCode, String personaMd) throws Exception {
        int count = 1;
        Files.writeString(dir.resolve("plugin.json"),
            KernelEvent.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(pjNode));
        if (javaFile != null && !javaCode.isBlank()) { Files.writeString(dir.resolve(javaFile), javaCode); count++; }
        if (!personaMd.isBlank())                    { Files.writeString(dir.resolve("persona.md"), personaMd); count++; }
        return count;
    }

    /** Replaces {@code destDir} by {@code staging}; the previous version is restored on any failure. */
    static void promote(Path staging, Path destDir, String backupName, OutputStream out) throws Exception {
        Path backup = null;
        if (Files.exists(destDir)) {
            killPlugin(destDir, out);
            backup = destDir.resolveSibling(backupName);
            move(destDir, backup);
        }
        try {
            move(staging, destDir);
        } catch (Exception e) {
            if (backup != null && !Files.exists(destDir)) move(backup, destDir);   // rollback
            throw new IllegalStateException("could not replace " + destDir.getFileName()
                    + " (previous version kept): " + e.getMessage(), e);
        }
        if (backup != null) deleteDirectory(backup);
        log("promoted → " + destDir.getFileName(), out);
    }

    static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to);
        }
    }

    // ── Validation ────────────────────────────────────────────────────────────

    static JsonNode parseAndValidatePluginJson(String pluginJson) throws Exception {
        JsonNode node;
        try {
            node = KernelEvent.MAPPER.readTree(pluginJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("plugin.json is not valid JSON: " + e.getMessage());
        }
        for (String req : List.of("id", "type", "version")) {
            if (!node.has(req) || node.get(req).asText().isBlank())
                throw new IllegalArgumentException("plugin.json missing required field: " + req);
        }
        // lifecycle is optional — inject default if absent
        if (!node.has("lifecycle") || node.get("lifecycle").isNull()) {
            ((ObjectNode) node).set("lifecycle",
                KernelEvent.MAPPER.createObjectNode().put("mode", "persistent"));
        }
        if (!node.has("launch") || !node.get("launch").has("command"))
            throw new IllegalArgumentException("plugin.json missing 'launch.command'");
        return node;
    }

    static String extractClassName(String javaCode) {
        Matcher m = Pattern.compile("public\\s+class\\s+(\\w+)").matcher(javaCode);
        if (m.find()) return m.group(1);
        throw new IllegalArgumentException("Cannot find 'public class <Name>' in javaCode");
    }

    // ── Directory routing ─────────────────────────────────────────────────────

    static Path resolveDestination(Path kiwiRoot, String type, String name) {
        return switch (type) {
            case "tool"   -> kiwiRoot.resolve("tools").resolve(name);
            case "agent"  -> kiwiRoot.resolve("agents").resolve(name);
            case "system" -> kiwiRoot.resolve("system").resolve(name);
            default       -> throw new IllegalArgumentException("Unknown plugin type: " + type);
        };
    }

    // ── Pre-build ─────────────────────────────────────────────────────────────

    static void prebuild(Path dir, String javaFile, OutputStream out) throws Exception {
        log("pre-building " + javaFile + "...", out);
        Process p = new ProcessBuilder(Jbang.cmd("jbang", "build", javaFile))
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .start();
        String buildOut = new String(p.getInputStream().readAllBytes());
        int exit = p.waitFor();
        if (exit != 0)
            throw new RuntimeException("jbang build failed (exit=" + exit + "): " + truncate(buildOut.trim(), 3000));
        log("build OK", out);
    }

    // ── Smoke gate ────────────────────────────────────────────────────────────

    /**
     * Starts a real kernel on a private socket, launches the staged plugin against it (env
     * MK8_SOCKET is inherited) and checks — through public capabilities only — that its
     * capability goes live; with {@code smokeTest} it also invokes it and validates the answer.
     */
    static String smokeGate(Path mk8Root, Path staging, JsonNode pjNode, JsonNode smokeTest,
                            OutputStream out) throws Exception {
        String capName = smokeTest != null && !smokeTest.path("capability").asText("").isBlank()
                ? smokeTest.path("capability").asText()
                : pjNode.path("capabilities").path(0).path("name").asText("");
        if (capName.isBlank()) return "smoke gate: skipped (no capability declared)";
        int timeoutSec = smokeTest != null ? smokeTest.path("timeoutSec").asInt(SMOKE_TIMEOUT_SEC) : SMOKE_TIMEOUT_SEC;

        Path logs   = Files.createTempDirectory("mk8-smoke-");
        Path socket = logs.resolve("k.sock");
        Process kernel = null, plugin = null;
        try {
            log("smoke: starting isolated kernel on " + socket, out);
            kernel = new ProcessBuilder(Jbang.cmd("jbang", mk8Root.resolve("kernel/Kernel.java").toString(),
                            "--socket=" + socket, "--scan=" + staging, "--log-level=WARN", "CapabilityInterceptor"))
                    .directory(mk8Root.resolve("kernel").toFile())
                    .redirectErrorStream(true).redirectOutput(logs.resolve("kernel.log").toFile())
                    .start();
            if (!KernelSocket.awaitAlive(socket, SMOKE_KERNEL_MS))
                throw new IllegalStateException("isolated kernel did not start\n" + tail(logs.resolve("kernel.log")));

            var pb = new ProcessBuilder(Jbang.cmd(toArray(pjNode.path("launch").path("command"))))
                    .directory(staging.toFile())
                    .redirectErrorStream(true).redirectOutput(logs.resolve("plugin.log").toFile());
            pb.environment().put("MK8_SOCKET", socket.toString());
            plugin = pb.start();

            long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
            while (!isLive(socket, capName)) {
                if (!plugin.isAlive())
                    throw new IllegalStateException("plugin exited (code " + plugin.exitValue() + ") before registering "
                            + capName + "\n" + tail(logs.resolve("plugin.log")));
                if (System.currentTimeMillis() > deadline)
                    throw new IllegalStateException(capName + " did not register within " + timeoutSec + "s\n"
                            + tail(logs.resolve("plugin.log")));
                Thread.sleep(500);
            }
            if (smokeTest == null || !smokeTest.has("input"))
                return "smoke gate: passed (starts and registers " + capName + ")";

            KernelClient.Reply r = KernelClient.invoke(socket, capName, smokeTest.get("input"), timeoutSec * 1000L);
            if (r == null)  throw new IllegalStateException(capName + " did not answer within " + timeoutSec + "s");
            if (!r.ok())    throw new IllegalStateException(capName + " answered capability.error: " + r.payload());
            validateSmokePayload(r.payload());
            return "smoke gate: passed (" + capName + " answered " + truncate(r.payload(), 200) + ")";
        } catch (Exception e) {
            throw new IllegalStateException("smoke gate failed: " + e.getMessage(), e);
        } finally {
            var procs = new ArrayList<ProcessHandle>();
            if (plugin != null) procs.add(plugin.toHandle());
            if (kernel != null) procs.add(kernel.toHandle());
            ProcessTree.stopAll(procs, 3_000);   // frees the staging dir before it is moved (Windows)
            deleteDirectory(logs);
        }
    }

    /** true when the isolated kernel lists {@code capName} as live. */
    static boolean isLive(Path socket, String capName) throws Exception {
        KernelClient.Reply r = KernelClient.invoke(socket, "system.capability.list", Map.of(), 5_000);
        if (r == null || !r.ok()) return false;
        JsonNode list = KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(r.payload()).path("result").asText("[]"));
        for (JsonNode c : list)
            if (capName.equals(c.path("capability").asText()) && c.path("live").asBoolean()) return true;
        return false;
    }

    /** A usable answer: valid JSON, no "error" field, a result that is not empty/null/{}. */
    static void validateSmokePayload(String payload) throws Exception {
        if (payload == null || payload.isBlank()) throw new IllegalStateException("empty smoke test payload");
        JsonNode node = KernelEvent.MAPPER.readTree(payload);
        if (node.has("error") && !node.get("error").asText("").isBlank())
            throw new IllegalStateException("payload contains error: " + node.get("error"));
        JsonNode res  = node.has("result") ? node.get("result") : node;
        String   text = res.isTextual() ? res.asText().trim() : res.toString().trim();
        if (text.isBlank() || "null".equalsIgnoreCase(text) || "{}".equals(text))
            throw new IllegalStateException("smoke test returned an empty result: " + payload);
    }

    static String tail(Path log) {
        try { return "--- output ---\n" + truncate(new String(Files.readAllBytes(log)), 1500); }
        catch (Exception e) { return ""; }
    }

    static String truncate(String s, int max) {
        return s.length() <= max ? s : "…" + s.substring(s.length() - max);
    }

    // ── Code formatting ───────────────────────────────────────────────────────

    /**
     * LLMs collapse newlines to spaces when embedding Java code in JSON strings.
     * This restores line breaks for JBang header directives (//DEPS, //SOURCES, etc.)
     * so that jbang can parse them. Java code inside the class compiles fine on one line.
     */
    /**
     * LLMs sometimes replace Java double-quote string delimiters with backticks
     * to avoid JSON escaping complexity when embedding code in a JSON string.
     * Backtick is not a valid Java string delimiter — replace any backtick-delimited
     * strings (and lone trailing backticks that replaced closing quotes) with ".
     */
    static String restoreQuotes(String code) {
        if (code == null || !code.contains("`")) return code;
        // Replace backtick-delimited template-literal-style strings: `content` → "content"
        code = code.replaceAll("`([^`\n]*)`", "\"$1\"");
        // Replace any remaining lone backticks (e.g., trailing backtick replacing closing ")
        return code.replace("`", "\"");
    }

    static String restoreNewlines(String code) {
        if (code == null) return code;
        // Always fix: JBang directives must have a space after the // prefix.
        // LLMs sometimes omit the space: //SOURCES../../ instead of //SOURCES ../../
        code = code.replaceAll("//(JAVA|DEPS|SOURCES|CP|GAV|FILES)(?![ \n])", "//$1 ");

        if (code.contains("\n")) return code; // already formatted — keep as-is

        // LLMs collapse newlines to spaces when embedding code in JSON strings.
        // Only fix the JBang header — that's the part jbang parses line-by-line.
        return code
            // Each JBang directive must be on its own line.
            // Negative lookbehind for '/' excludes the shebang triple-slash.
            .replaceAll("(?<![/]) *//(?=JAVA |DEPS |SOURCES |CP |GAV |FILES )", "\n//")
            // After the last //SOURCES .java filename, the Java source starts.
            .replaceAll("(?<=\\.java) *(?=import )", "\n");
    }

    /** Counts unbalanced braces outside string literals and appends missing closing braces. */
    static String fixUnbalancedBraces(String code) {
        if (code == null) return code;
        int depth = 0;
        boolean inString = false;
        boolean escape   = false;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (escape)          { escape = false; continue; }
            if (c == '\\' && inString) { escape = true; continue; }
            if (c == '"')        { inString = !inString; continue; }
            if (!inString) {
                if (c == '{') depth++;
                else if (c == '}') depth--;
            }
        }
        if (depth > 0) {
            StringBuilder sb = new StringBuilder(code.trim());
            for (int i = 0; i < depth; i++) sb.append("\n}");
            return sb.toString();
        }
        return code;
    }

    /** Injects missing imports for common Java types that LLMs frequently forget. */
    static String fixMissingImports(String code) {
        if (code == null) return code;
        record Rule(String trigger, String importLine) {}
        var rules = List.of(
            new Rule("Map.",              "import java.util.Map;"),
            new Rule("List.",             "import java.util.List;"),
            new Rule("ArrayList",         "import java.util.ArrayList;"),
            new Rule("HashMap",           "import java.util.HashMap;"),
            new Rule("AtomicLong",        "import java.util.concurrent.atomic.AtomicLong;"),
            new Rule("AtomicInteger",     "import java.util.concurrent.atomic.AtomicInteger;"),
            new Rule("Instant.",          "import java.time.Instant;"),
            new Rule("LocalDateTime",     "import java.time.LocalDateTime;"),
            new Rule("Duration.",         "import java.time.Duration;"),
            new Rule("Collections.",      "import java.util.Collections;"),
            new Rule("Optional",          "import java.util.Optional;")
        );
        for (var rule : rules) {
            if (code.contains(rule.trigger()) && !code.contains(rule.importLine())) {
                code = injectImport(code, rule.importLine());
            }
        }
        return code;
    }

    /** Kiwi plugins use only static methods — class-level fields must be static.
     *  Converts: private Type field = ... → private static final Type field = ... */
    static String fixNonStaticFields(String code) {
        if (code == null) return code;
        return code.replaceAll(
            "private (?!static )([A-Z][\\w<>, \\[\\]]*) ([a-z]\\w+) =",
            "private static final $1 $2 =");
    }

    /** LLMs sometimes declare `KernelEvent event = ...` inside the try block, making it
     *  out of scope in the catch block. Move it before the try if it's the first statement. */
    static String fixEventScoping(String code) {
        if (code == null || !code.contains("KernelEvent event = KernelEvent.MAPPER.readValue")) return code;
        return code.replaceAll(
            "([ \\t]*)try \\{(\\r?\\n)([ \\t]+)(KernelEvent event = KernelEvent\\.MAPPER\\.readValue\\(json, KernelEvent\\.class\\);)",
            "$1$4$2$1try {");
    }

    static String injectImport(String code, String importLine) {
        // Insert after the last existing import statement
        int lastImport = code.lastIndexOf("\nimport ");
        if (lastImport >= 0) {
            int end = code.indexOf('\n', lastImport + 1);
            if (end < 0) end = code.length();
            return code.substring(0, end) + "\n" + importLine + code.substring(end);
        }
        // No existing imports — insert before 'public class'
        int classIdx = code.indexOf("public class ");
        if (classIdx >= 0) return code.substring(0, classIdx) + importLine + "\n" + code.substring(classIdx);
        return importLine + "\n" + code;
    }

    // ── Overwrite helpers ─────────────────────────────────────────────────────

    /**
     * Asks the kernel to stop the plugin being replaced (system.plugin.stop). The kernel owns
     * every plugin's lifecycle: it stops the process tree on any OS and suppresses the
     * auto-restart that a plain kill would trigger.
     */
    static void killPlugin(Path destDir, OutputStream out) throws Exception {
        Path pjPath = destDir.resolve("plugin.json");
        if (out == null || !Files.exists(pjPath)) return;
        String pluginId = KernelEvent.MAPPER.readTree(pjPath.toFile()).path("id").asText("");
        if (pluginId.isBlank()) return;
        PluginBase.publish(KernelEvent.of("system.plugin.stop",
                KernelEvent.MAPPER.writeValueAsString(Map.of("pluginId", pluginId)), "plugin-installer"), out);
        Thread.sleep(1500); // grace for the process to exit before its directory is replaced
        log("requested stop of " + pluginId, out);
    }

    static void deleteDirectory(Path dir) throws Exception {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder())
                .forEach(p -> { try { Files.delete(p); } catch (Exception ignored) {} });
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    static String relative(Path root, Path p) {
        try { return root.relativize(p).toString(); }
        catch (Exception e) { return p.toString(); }
    }

    static String[] toArray(JsonNode arr) {
        if (arr == null || !arr.isArray()) return new String[0];
        String[] r = new String[arr.size()];
        for (int i = 0; i < arr.size(); i++) r[i] = arr.get(i).asText();
        return r;
    }

    static void log(String msg, OutputStream out) {
        System.out.println("[PLUGIN-INSTALLER] " + msg);
    }
}
