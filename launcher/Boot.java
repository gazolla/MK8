///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../helpers/BootHelper.java
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../kernel/interceptors/plugin/PluginEnv.java
//SOURCES ../agent/LlmEndpoints.java
//SOURCES App.java
//SOURCES ../helpers/Plugins.java
//SOURCES Overrides.java

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/**
 * Boot — the platform's launcher for an MK8 application (a folder under projects/ with agents/,
 * system/ and tools/). The single boot mechanism: mk8.java start|dev, an application's own
 * Start.java and Dev.java all delegate to it.
 *
 * Discovers what to launch by scanning the application's plugin.json files that carry a "launch"
 * block (skipping on-demand plugins — the PluginInterceptor spawns those lazily). Only the
 * Kernel is hardcoded: it has no plugin.json and it receives the interceptor stack as args.
 *
 * Usage (from the MK8 root; or from inside the application's folder, without --app):
 *   jbang mk8 start <app>                  — start with the interactive Console
 *   jbang mk8 dev <app>                    — headless (no Console); stay up until Ctrl+C
 *   jbang launcher/Boot.java --app <app> [--dev] [--clean] [--reset-memory] [--no-onboard]
 *   --clean: clear logs before starting · --reset-memory: delete session DBs before starting
 *
 * Socket: follows KernelSocket (-Dmk8.socket, env MK8_SOCKET, /tmp/mk8/kernel.sock). A live kernel
 * on that socket aborts the boot; a stale socket file left by a crash is removed.
 * Shutdown (Ctrl+C, Console /quit, kernel death): plugins first, then the kernel — each as a whole
 * process tree, politely and then forcibly after a grace period.
 *
 * Adding a plugin? Just give its plugin.json a "launch" block — no change here.
 */
public class Boot {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final List<Process> children = new ArrayList<>();

    static final Path SOCKET            = Path.of(KernelSocket.PATH);
    static final long KERNEL_READY_MS   = 30_000;  // first run may compile the kernel
    /** The kernel answers any invoke still unanswered after this with a timeout (default 600 s):
     *  a plugin created or changed in the background takes longer (research, generate, review, build). */
    static final int  KERNEL_IN_FLIGHT_SECONDS = 2_700;
    static final long PLUGIN_GRACE_MS   = 3_500;
    static final long KERNEL_GRACE_MS   = 2_000;

    static volatile Process kernelProcess;       // its death ends the boot (exit 1)
    static volatile Process interactiveProcess;  // the Console; its exit ends the boot (exit 0)
    static volatile Map<String, String> dotEnv = Map.of();
    static volatile String appName = "app";
    static volatile Path mk8RootDir;
    static volatile Path appProjectDir;
    static volatile String controlToken;
    static volatile Path controlPath;
    static final int  MAX_RAPID_RESTARTS = 3;
    static final long RAPID_WINDOW_MS    = 60_000;
    static final Deque<Long> restartTimes = new ArrayDeque<>();

    record ControlRequest(String action, String source, String sessionId) {}

    /**
     * The interceptor stack, passed to the Kernel as launch args. AccessInterceptor (who may call a
     * "guarded" capability from a conversation; inert without an "accessPolicy" plugin) comes before
     * the idempotency cache, so a cached answer never reaches a conversation the policy refuses.
     */
    static final String[] INTERCEPTORS = {
        "SecurityInterceptor", "AccessInterceptor", "IdempotencyInterceptor", "CapabilityInterceptor",
        "PluginInterceptor", "BlackboardInterceptor", "LogInterceptor"
    };

    /** Interceptors compiled with the kernel from outside Kernel.java's own //SOURCES (jbang -s). */
    static final String[] EXTRA_SOURCES = { "interceptors/access/AccessInterceptor.java" };

    /** Resolved kernel extension sources and ordered interceptor stack (defaults + declarative + env). */
    record KernelExtensions(List<String> extraSources, List<String> interceptors) {}

    /**
     * Resolves kernel extensions from safe defaults, optional declarative config
     * ({@code app.json -> "kernel"} and/or {@code kernel.json}), and env overrides
     * ({@code MK8_EXTRA_SOURCES}, {@code MK8_EXTRA_INTERCEPTORS}).
     *
     * Interceptor directives support:
     *   - {@code before:<Target>:<Name>} — inserts Name immediately before Target
     *   - {@code after:<Target>:<Name>}  — inserts Name immediately after Target
     *   - {@code <Name>}                 — appends Name if not already present
     */
    static KernelExtensions resolveKernelExtensions(Path kernelDir, Path projectDir, Map<String, String> env) {
        LinkedHashSet<String> sources = new LinkedHashSet<>(Arrays.asList(EXTRA_SOURCES));
        List<String> interceptors = new ArrayList<>(Arrays.asList(INTERCEPTORS));

        if (projectDir != null) {
            applyDeclarativeExtensions(projectDir.resolve("app.json"), true, kernelDir, projectDir, sources, interceptors);
            applyDeclarativeExtensions(projectDir.resolve("kernel.json"), false, kernelDir, projectDir, sources, interceptors);
        }
        if (env != null) {
            for (String src : splitExtensionList(env.get("MK8_EXTRA_SOURCES"))) {
                sources.add(resolveExtensionSource(src, kernelDir, projectDir));
            }
            for (String spec : splitExtensionList(env.get("MK8_EXTRA_INTERCEPTORS"))) {
                applyInterceptorSpec(interceptors, spec);
            }
        }
        return new KernelExtensions(List.copyOf(sources), List.copyOf(interceptors));
    }

    private static void applyDeclarativeExtensions(
            Path file, boolean nestedUnderKernel, Path kernelDir, Path projectDir,
            LinkedHashSet<String> sources, List<String> interceptors) {
        if (!Files.isRegularFile(file)) return;
        try {
            JsonNode root = MAPPER.readTree(file.toFile());
            JsonNode cfg = nestedUnderKernel ? root.path("kernel") : root;
            if (!cfg.isObject()) return;
            for (JsonNode n : cfg.path("extraSources")) {
                String src = n.asText("").strip();
                if (!src.isEmpty()) sources.add(resolveExtensionSource(src, kernelDir, projectDir));
            }
            for (JsonNode n : cfg.path("interceptors")) {
                String spec = n.asText("").strip();
                if (!spec.isEmpty()) applyInterceptorSpec(interceptors, spec);
            }
        } catch (Exception e) {
            System.err.println("[BOOT] WARNING: ignoring unreadable kernel extensions in " + file + ": " + e.getMessage());
        }
    }

    static List<String> splitExtensionList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : raw.split("[,;]")) {
            String s = part.strip();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    static String resolveExtensionSource(String raw, Path kernelDir, Path projectDir) {
        Path p = Path.of(raw);
        if (p.isAbsolute()) return p.normalize().toString();
        if (kernelDir != null && Files.exists(kernelDir.resolve(p))) return raw;
        if (projectDir != null && Files.exists(projectDir.resolve(p))) {
            return projectDir.resolve(p).toAbsolutePath().normalize().toString();
        }
        return raw;
    }

    static void applyInterceptorSpec(List<String> interceptors, String spec) {
        if (spec == null || spec.isBlank()) return;
        String s = spec.strip();
        if (s.startsWith("before:")) {
            String[] parts = s.split(":", 3);
            if (parts.length == 3 && !parts[1].isBlank() && !parts[2].isBlank()) {
                String target = parts[1].strip(), name = parts[2].strip();
                interceptors.remove(name);
                int idx = interceptors.indexOf(target);
                interceptors.add(idx >= 0 ? idx : 0, name);
                return;
            }
        } else if (s.startsWith("after:")) {
            String[] parts = s.split(":", 3);
            if (parts.length == 3 && !parts[1].isBlank() && !parts[2].isBlank()) {
                String target = parts[1].strip(), name = parts[2].strip();
                interceptors.remove(name);
                int idx = interceptors.indexOf(target);
                if (idx >= 0) interceptors.add(idx + 1, name);
                else interceptors.add(name);
                return;
            }
        }
        if (!interceptors.contains(s)) interceptors.add(s);
    }

    /**
     * Folders that never hold installed plugins: agent drafts (workspace), runtime state.
     * One list for both scans — the kernel's catalog (--scan-exclude) and Boot's launch list —
     * which also both skip names starting with "." or "_" (e.g. the installer's _staging/_backup).
     */
    static final List<String> SCAN_EXCLUDE = List.of("workspace", "data", "logs");

    /**
     * Where an instance keeps its state. The owner's instance sets none (the defaults under
     * projects/<app>/ and ~/.kiwi); an isolated one (its own MK8_SOCKET) must set them all — Boot
     * refuses a partial set, so a test instance can never write into the owner's data.
     */
    static final List<String> INSTANCE_VARS = List.of(
        "MK8_LOGS_DIR", "MK8_MIND_DIR", "MK8_WORKSPACE_DIR", "MK8_SCRATCH_DIR", "MK8_VAULT_DIR",
        "MK8_BUDGET_FILE", "MK8_WORKFLOW_DB", "MK8_TRIAGE_FILE", "MK8_SESSIONS_DIR", "MK8_MCP_CONFIG");

    record Plugin(String name, Path dir, String[] command,
                  int order, int delayAfterMs, boolean interactive, String prebuild) {}

    public static void main(String[] args) throws Exception {
        var argList     = Arrays.asList(args);
        boolean dev         = argList.contains("--dev") || argList.contains("--headless");
        boolean clean       = argList.contains("--clean");
        boolean resetMemory = argList.contains("--reset-memory");
        boolean strictInterceptors = argList.contains("--strict-interceptors");
        inheritEnv = argList.contains("--inherit-env");

        Path root;
        try { root = BootHelper.findOrDownloadRoot(args); }
        catch (IllegalStateException e) { System.err.println(e.getMessage()); System.exit(2); return; }
        Path projectDir;
        try { projectDir = App.dir(root, args); }
        catch (IllegalArgumentException e) { System.err.println("[BOOT] ERROR: " + e.getMessage()); System.exit(2); return; }
        appName         = projectDir.getFileName().toString();
        mk8RootDir      = root.toAbsolutePath().normalize();
        appProjectDir   = projectDir.toAbsolutePath().normalize();
        controlPath     = controlFile(SOCKET);
        try {
            List<String> updated = App.syncHelpers(root, projectDir);
            if (!updated.isEmpty()) System.out.println("[BOOT] Platform helpers brought up to date: " + String.join(", ", updated));
        } catch (IOException e) { System.err.println("[BOOT] WARNING: could not update the platform helpers: " + e.getMessage()); }
        dotEnv          = BootHelper.loadDotEnv(root, projectDir);
        Overrides.lost(projectDir).forEach((id, fields) -> System.out.println("[BOOT] WARNING: an update of " + id + " replaced your choice of "
                + String.join(", ", fields) + ". To reapply it: jbang mk8 builder " + appName));

        Map<String, String> env = new HashMap<>(System.getenv());
        env.putAll(dotEnv);
        List<String> missing = BootHelper.missingIsolationVars(INSTANCE_VARS, env,
                !KernelSocket.DEFAULT.equals(KernelSocket.PATH));
        if (!missing.isEmpty()) {
            System.err.println("[BOOT] ERROR: partial isolation — this instance would write into another one's data.");
            System.err.println("[BOOT] An instance on its own socket sets all of " + INSTANCE_VARS
                    + " (and MK8_SOCKET); the owner's sets none. Missing: " + missing);
            System.exit(1);
        }
        File kernelDir  = root.resolve("kernel").toFile();
        String logsEnv  = System.getenv("MK8_LOGS_DIR");            // an isolated instance keeps its logs apart
        File logsDir    = (logsEnv != null && !logsEnv.isBlank() ? Path.of(logsEnv) : projectDir.resolve("logs")).toFile();
        logsDir.mkdirs();
        Files.createDirectories(projectDir.resolve("data"));
        Files.createDirectories(projectDir.resolve("workspace")); // agent file-output sandbox

        if (clean) {
            File[] logs = logsDir.listFiles((d, n) -> n.endsWith(".log"));
            if (logs != null) for (File f : logs) f.delete();
            System.out.println("[BOOT] Logs cleared.");
        }
        if (resetMemory) {
            File dataDir = projectDir.resolve("data").toFile();
            File[] dbs = dataDir.listFiles((d, n) -> n.startsWith("sessions-") && n.endsWith(".db"));
            if (dbs != null && dbs.length > 0) {
                for (File db : dbs) db.delete();
                System.out.println("[BOOT] Session memory reset: deleted " + dbs.length + " DB file(s).");
            } else {
                System.out.println("[BOOT] Session memory reset: no DB files found.");
            }
        }

        Map<String, Long> logSizesAtStart = logSizes(logsDir);   // logs append across runs: this boot starts here
        System.out.printf("[BOOT] Starting " + appName + " (%s) from %s%n", dev ? "headless" : "interactive", projectDir);
        System.out.println("[BOOT] Logs → " + logsDir.getAbsolutePath() + "/");

        // Guard BEFORE the shutdown hook exists: a live kernel means another instance is up (a
        // second one causes duplicate subscribers and silently wrong responses), and exiting here
        // must not delete that instance's socket. A stale file from a crash is simply removed.
        try {
            KernelSocket.claim(SOCKET);
        } catch (IllegalStateException e) {
            System.err.println("[BOOT] ERROR: " + e.getMessage());
            System.err.println("[BOOT] Another instance is running. Run `jbang mk8 stop` first.");
            System.exit(1);
        }

        Runtime.getRuntime().addShutdownHook(new Thread(Boot::shutdown));
        // mk8 stop (launcher/Stop.java) ends this boot's process tree through this pid (see KernelSocket.pidFile).
        Files.createDirectories(SOCKET.toAbsolutePath().getParent());
        Files.writeString(KernelSocket.pidFile(SOCKET), Long.toString(ProcessHandle.current().pid()));

        dotEnv = maybeRunOnboard(argList, dev, root, projectDir, dotEnv);

        boolean firstBoot = true;
        while (true) {
            if (!firstBoot) {
                dotEnv = BootHelper.loadDotEnv(root, projectDir);
                Overrides.lost(projectDir).forEach((id, fields) -> System.out.println("[BOOT] WARNING: an update of " + id + " replaced your choice of "
                        + String.join(", ", fields) + ". To reapply it: jbang mk8 builder " + appName));
                env = new HashMap<>(System.getenv());
                env.putAll(dotEnv);
                logSizesAtStart = logSizes(logsDir);
                KernelSocket.claim(SOCKET);
                Files.writeString(KernelSocket.pidFile(SOCKET), Long.toString(ProcessHandle.current().pid()));
            }
            firstBoot = false;
            controlToken = newToken();
            try { Files.deleteIfExists(controlPath); } catch (Exception ignored) {}

            Map<String, List<String>> missingKeys = missingLlmKeys(projectDir, dotEnv);
            logMissingLlmKeys(logsDir.toPath(), missingKeys);       // before the kernel writes there: the triage reads it back

            // ── Kernel (receives default + declarative/env interceptor stack as args) ─
            KernelExtensions ext = resolveKernelExtensions(kernelDir.toPath(), projectDir, env);
            List<String> kernelCmd = new ArrayList<>(List.of(
                    "jbang", "-R=-Dmk8.idempotency.inFlightSeconds=" + KERNEL_IN_FLIGHT_SECONDS));
            for (String src : ext.extraSources()) kernelCmd.add("--sources=" + src);
            kernelCmd.addAll(List.of("Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projectDir.toFile().getAbsolutePath(),
                    "--scan-exclude=" + String.join(",", SCAN_EXCLUDE)));
            if (strictInterceptors || "true".equalsIgnoreCase(env.get("MK8_STRICT_INTERCEPTORS"))) {
                kernelCmd.add("--strict-interceptors");
            }
            if (inheritEnv) kernelCmd.add("--inherit-env");
            kernelCmd.addAll(ext.interceptors());
            kernelProcess = spawn("Kernel", null, kernelDir, logsDir, false, kernelCmd.toArray(new String[0]));
            if (!KernelSocket.awaitAlive(SOCKET, KERNEL_READY_MS)) {
                System.err.println("[BOOT] ERROR: kernel did not open " + SOCKET + " — see logs/Kernel.log");
                System.exit(1);
            }

            // ── Everything else — discovered from plugin.json "launch" blocks ────────
            List<Plugin> plugins = discover(projectDir);
            int[] tiers = plugins.stream().mapToInt(Plugin::order).distinct().sorted().toArray();

            for (int tier : tiers) {
                List<Plugin> group = plugins.stream().filter(p -> p.order == tier).toList();

                // Build every entry script of the tier one at a time BEFORE spawning it: concurrent
                // `jbang` compilations (e.g. right after an SDK change) collide on JBang's cache and
                // the losers never start. A cached build is a no-op, so this is cheap on later boots.
                Set<Path> built = new LinkedHashSet<>();
                for (Plugin p : group) {
                    Path src = p.prebuild != null ? p.dir.resolve(p.prebuild) : entryScript(p);
                    if (src != null && built.add(src.normalize())) prebuild(src.normalize(), logsDir);
                }
                Map<Plugin, Process> started = new LinkedHashMap<>();
                for (Plugin p : group) {
                    if (p.interactive) continue;
                    started.put(p, spawn(p.name, p.dir, p.dir.toFile(), logsDir, false, p.command));
                    sleep(p.delayAfterMs);                            // spacing between jbang runs: Jbang.cmd() paces
                }
                relaunchEarlyFailures(started, logsDir);
            }

            warnMissingLlmKeys(missingKeys);
            showPluginErrors(logsDir, logSizesAtStart);

            // Interactive plugins (Console) last — only in interactive mode.
            if (!dev) {
                plugins.stream().filter(Plugin::interactive)
                        .sorted(Comparator.comparingInt(Plugin::order))
                        .forEach(p -> {
                            try { interactiveProcess = spawn(p.name, p.dir, p.dir.toFile(), logsDir, true, p.command); }
                            catch (Exception e) { System.err.println("[BOOT] ERROR spawning " + p.name + ": " + e); }
                        });
            }

            System.out.println("[BOOT] All components started."
                    + (dev ? " Waiting for Ctrl+C..." : " Ctrl+C to stop."));

            // Other plugins may die and come back — the kernel's PluginInterceptor supervises and
            // restarts them (the new process is not our child). Only the kernel, the Console, or an
            // authenticated control request (restart/stop) end this cycle.
            boolean restartRequested = false;
            while (true) {
                ControlRequest req = readControlRequest(controlPath, controlToken);
                if (req != null) {
                    if ("stop".equals(req.action())) {
                        System.out.println("[BOOT] Stop requested" + (req.source().isEmpty() ? "" : " by " + req.source()) + ". Shutting down.");
                        System.exit(0);
                    }
                    if ("restart".equals(req.action())) {
                        if (!allowRestart(restartTimes, System.currentTimeMillis(), MAX_RAPID_RESTARTS, RAPID_WINDOW_MS)) {
                            System.err.println("[BOOT] Restart refused: more than " + MAX_RAPID_RESTARTS
                                    + " restarts in " + (RAPID_WINDOW_MS / 1000) + "s.");
                        } else {
                            System.out.println("[BOOT] Restart requested" + (req.source().isEmpty() ? "" : " by " + req.source()) + ". Restarting...");
                            restartRequested = true;
                            break;
                        }
                    }
                }
                if (!kernelProcess.isAlive()) {
                    System.err.println("[BOOT] Kernel exited unexpectedly. Shutting down.");
                    System.exit(1);
                }
                if (interactiveProcess != null && !interactiveProcess.isAlive()) {
                    // Console may have exited right as a control request was written; check once more.
                    ControlRequest late = readControlRequest(controlPath, controlToken);
                    if (late != null && "restart".equals(late.action())
                            && allowRestart(restartTimes, System.currentTimeMillis(), MAX_RAPID_RESTARTS, RAPID_WINDOW_MS)) {
                        System.out.println("[BOOT] Restart requested. Restarting...");
                        restartRequested = true;
                        break;
                    }
                    System.out.println("[BOOT] Console exited. Shutting down.");
                    System.exit(0);
                }
                sleep(500);
            }
            if (restartRequested) {
                stopChildren(false);
                sleep(500);
            }
        }
    }

    static final int  LAUNCH_ATTEMPTS = 3;
    static final long EARLY_EXIT_MS   = 3_000;

    /**
     * Relaunches plugins that died right after start with an error. Several `jbang` processes
     * starting together can collide on JBang's cache files (seen on Windows); a later, staggered
     * attempt succeeds. Plugins that run longer are supervised by the kernel's PluginInterceptor instead.
     */
    static void relaunchEarlyFailures(Map<Plugin, Process> started, File logsDir) throws Exception {
        for (int attempt = 2; attempt <= LAUNCH_ATTEMPTS; attempt++) {
            sleep(EARLY_EXIT_MS);
            boolean any = false;
            for (var e : started.entrySet()) {
                Process p = e.getValue();
                if (p.isAlive() || p.exitValue() == 0) continue;
                Plugin pl = e.getKey();
                System.out.println("[BOOT] " + pl.name + " exited early (code " + p.exitValue()
                        + ") — relaunching, attempt " + attempt + "/" + LAUNCH_ATTEMPTS);
                e.setValue(spawn(pl.name, pl.dir, pl.dir.toFile(), logsDir, false, pl.command));
                sleep(Jbang.LAUNCH_GAP_MS * 2);   // one at a time — relaunching together would collide again
                any = true;
            }
            if (!any) return;
        }
    }

    /** Plugins first (the kernel stays up while they disconnect), then the kernel. */
    static void shutdown() {
        stopChildren(true);
    }

    static synchronized void stopChildren(boolean finalExit) {
        if (finalExit) System.out.println("\n[BOOT] Shutting down...");
        ProcessTree.stopAll(children.stream().filter(p -> p != kernelProcess)
                .map(Process::toHandle).toList(), PLUGIN_GRACE_MS);
        if (kernelProcess != null) ProcessTree.stop(kernelProcess, KERNEL_GRACE_MS);
        children.clear();
        kernelProcess = null;
        interactiveProcess = null;
        try { Files.deleteIfExists(SOCKET); } catch (Exception ignored) {}
        if (controlPath != null) try { Files.deleteIfExists(controlPath); } catch (Exception ignored) {}
        if (finalExit) try { Files.deleteIfExists(KernelSocket.pidFile(SOCKET)); } catch (Exception ignored) {}
    }

    // ── Authenticated control channel (<socket>.ctrl) ────────────────────────

    static Path controlFile(Path socket) {
        return socket.resolveSibling(socket.getFileName() + ".ctrl");
    }

    static String newToken() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /**
     * Reads and consumes a control file written by an authorized plugin (e.g. system/platform).
     * Fail-closed: missing/corrupt file, missing/wrong token, or unknown action returns null.
     */
    static ControlRequest readControlRequest(Path ctrl, String expectedToken) {
        if (ctrl == null || !Files.isRegularFile(ctrl)) return null;
        String raw;
        try {
            raw = Files.readString(ctrl, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        } finally {
            try { Files.deleteIfExists(ctrl); } catch (Exception ignored) {}
        }
        if (expectedToken == null || expectedToken.isBlank()) {
            System.err.println("[BOOT] WARNING: ignoring control request (no control token active).");
            return null;
        }
        try {
            JsonNode j = MAPPER.readTree(raw);
            String tok = j.path("token").asText("");
            String action = j.path("action").asText("").strip().toLowerCase(Locale.ROOT);
            if (!MessageDigest.isEqual(tok.getBytes(StandardCharsets.UTF_8), expectedToken.getBytes(StandardCharsets.UTF_8))) {
                System.err.println("[BOOT] WARNING: ignoring control request with invalid token.");
                return null;
            }
            if (!"restart".equals(action) && !"stop".equals(action)) {
                System.err.println("[BOOT] WARNING: ignoring unknown control action: " + action);
                return null;
            }
            return new ControlRequest(action, j.path("source").asText(""), j.path("sessionId").asText(""));
        } catch (Exception e) {
            System.err.println("[BOOT] WARNING: ignoring malformed control file: " + e.getMessage());
            return null;
        }
    }

    /** Rapid-restart guard: allows at most {@code max} restarts within {@code windowMs}. */
    static boolean allowRestart(Deque<Long> history, long nowMs, int max, long windowMs) {
        while (!history.isEmpty() && nowMs - history.peekFirst() > windowMs) history.pollFirst();
        if (history.size() >= max) return false;
        history.addLast(nowMs);
        return true;
    }

    // ── Plugin discovery ─────────────────────────────────────────────────────

    /** Same rule as the kernel scan: no folder starting with "." or "_", none in SCAN_EXCLUDE. */
    static boolean excluded(Path relativeDir) {
        for (Path part : relativeDir) {
            String n = part.toString();
            if (n.startsWith(".") || n.startsWith("_") || SCAN_EXCLUDE.contains(n)) return true;
        }
        return false;
    }

    /**
     * When starting interactively without a .env file and with missing primary LLM keys,
     * offers the platform's onboarding (launcher/Onboard.java) before starting the kernel, then
     * reloads .env.
     */
    static Map<String, String> maybeRunOnboard(List<String> args, boolean dev,
                                               Path root, Path projectDir,
                                               Map<String, String> currentDotEnv) throws Exception {
        if (dev || args.contains("--no-onboard") || System.console() == null) return currentDotEnv;
        if (Files.isRegularFile(projectDir.resolve(".env"))) return currentDotEnv;
        if (missingLlmKeys(projectDir, currentDotEnv).isEmpty()) return currentDotEnv;

        System.out.println("[BOOT] No .env file found and required LLM key(s) are not set.");
        System.out.print("[BOOT] Run the onboarding now? [Y/n]: ");
        System.out.flush();
        String ans = System.console().readLine();
        if (ans != null && !ans.isBlank()) {
            String t = ans.strip().toLowerCase(Locale.ROOT);
            if (!t.startsWith("y") && !t.startsWith("s")) return currentDotEnv;
        }
        int code = new ProcessBuilder(Jbang.cmd("jbang", root.resolve("launcher/Onboard.java").toString(), "--app=" + appName, "--from-boot"))
                .directory(projectDir.toFile())
                .inheritIO()
                .start()
                .waitFor();
        if (code != 0) System.err.println("[BOOT] Onboarding exited with code " + code + "; continuing.");
        return BootHelper.loadDotEnv(root, projectDir);
    }

    /**
     * Says in the terminal which LLM keys are missing and which plugins they silence — the
     * agents only log it in their own files, and without a key they cannot answer at all.
     * Uses LlmEndpoints, the same rule the agents use to pick their key.
     */
    static Map<String, List<String>> missingLlmKeys(Path projectDir, Map<String, String> extraEnv) {
        Map<String, List<String>> missing = new TreeMap<>();
        try (var walk = Files.walk(projectDir)) {
            for (Path pf : walk.filter(p -> p.getFileName().toString().equals("plugin.json"))
                               .filter(p -> !excluded(projectDir.relativize(p.getParent()))).sorted().toList()) {
                JsonNode json = MAPPER.readTree(pf.toFile());
                if (!json.has("llm")) continue;
                String key = LlmEndpoints.missingPrimaryKey(json.path("llm"), new PluginConfig(json),
                        k -> System.getenv(k) != null ? System.getenv(k) : extraEnv.get(k));
                if (key != null) missing.computeIfAbsent(key, k -> new ArrayList<>()).add(json.path("id").asText("?"));
            }
        } catch (Exception e) {
            System.err.println("[BOOT] could not check LLM keys: " + e.getMessage());
        }
        return missing;
    }

    /**
     * The start and the same check as ERROR lines in logs/system.log (its format): the triage, once
     * connected, reads back the errors logged before it and tells the owner the exact step at once —
     * and closes the start-up problems of an earlier start that this one no longer has.
     */
    static void logMissingLlmKeys(Path logsDir, Map<String, List<String>> missing) {
        String ts = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"));
        StringBuilder b = new StringBuilder("[" + ts + "] [INFO] [boot] " + appName + " starting" + System.lineSeparator());   // a problem of the last start not seen now is gone
        missing.forEach((key, ids) -> b.append("[").append(ts).append("] [ERROR] [boot] environment variable ").append(key)
                .append(" is not set — ").append(String.join(", ", ids)).append(" cannot reach the LLM").append(System.lineSeparator()));
        try {
            Files.writeString(logsDir.resolve("system.log"), b, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception e) {
            System.err.println("[BOOT] could not write the missing keys to system.log: " + e.getMessage());
        }
    }

    static void warnMissingLlmKeys(Map<String, List<String>> missing) {
        missing.forEach((key, ids) -> System.err.println("[BOOT] WARNING: " + key + " is not set — " + String.join(", ", ids)
                + " cannot reach the LLM and will not answer. Set it in .env or in this terminal and start again:"
                + "\n         PowerShell: $env:" + key + " = \"...\"    bash: export " + key + "=..."));
    }

    static Map<String, Long> logSizes(File logsDir) {
        Map<String, Long> sizes = new HashMap<>();
        File[] logs = logsDir.listFiles((d, n) -> n.endsWith(".log"));
        if (logs != null) for (File f : logs) sizes.put(f.getName(), f.length());
        return sizes;
    }

    /**
     * The "ERROR:" lines the plugins wrote in their logs during this boot (a refused Telegram
     * token, a missing key…), shown once in the terminal before the console takes it — otherwise
     * a plugin that cannot work just stays silent. Each distinct line once, named by the plugin's
     * own log (system.log only repeats those lines).
     */
    static void showPluginErrors(File logsDir, Map<String, Long> sizesAtStart) {
        Set<String> seen = new LinkedHashSet<>();
        File[] logs = logsDir.listFiles((d, n) -> n.endsWith(".log") && !n.equals("prebuild.log") && !n.equals("system.log"));
        if (logs == null) return;
        Arrays.sort(logs);
        for (File f : logs) {
            long from = sizesAtStart.getOrDefault(f.getName(), 0L);
            if (f.length() <= from) continue;
            try (var raf = new RandomAccessFile(f, "r")) {
                raf.seek(from);
                byte[] tail = new byte[(int) Math.min(raf.length() - from, 4_000_000)];
                raf.readFully(tail);
                for (String line : new String(tail, java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                    var m = ERROR_LINE.matcher(line);                  // the line's own level, not text inside it
                    if (m.find() && seen.add(m.group(1).strip()))
                        System.err.println("[BOOT] " + f.getName().replace(".log", "") + ": " + m.group(1).strip());
                }
            } catch (Exception ignored) {}
        }
    }

    /** "[time] [SOURCE] ERROR: …" (the time is optional): group 1 is "[SOURCE] ERROR: …". */
    static final java.util.regex.Pattern ERROR_LINE =
            java.util.regex.Pattern.compile("^(?:\\[[0-9-]+ [0-9:.]+\\] )?(\\[[^\\]]+\\] ERROR: .*)");

    static List<Plugin> discover(Path projectDir) throws Exception {
        List<Plugin> result = new ArrayList<>();
        List<Path> pluginFiles;
        try (var walk = Files.walk(projectDir)) {
            pluginFiles = walk.filter(p -> p.getFileName().toString().equals("plugin.json"))
                              .filter(p -> !excluded(projectDir.relativize(p.getParent())))
                              .sorted().toList();
        }
        for (Path pf : pluginFiles) {
            JsonNode json   = MAPPER.readTree(pf.toFile());
            JsonNode launch = json.path("launch");
            if (launch.isMissingNode()) continue;                                    // not a boot entry
            if ("on-demand".equals(json.path("lifecycle").path("mode").asText())) continue; // lazy-spawned

            result.add(new Plugin(
                    launch.path("name").asText(json.path("id").asText("?")),
                    pf.getParent(),
                    toArray(launch.path("command")),
                    launch.path("order").asInt(99),
                    launch.path("delayAfterMs").asInt(0),
                    launch.path("interactive").asBoolean(false),
                    launch.has("prebuild") ? launch.get("prebuild").asText() : null));
        }
        result.sort(Comparator.comparingInt(Plugin::order));
        return result;
    }

    /** The first .java argument of the launch command (the script jbang runs), resolved to the plugin dir. */
    static Path entryScript(Plugin p) {
        return Arrays.stream(p.command).filter(a -> a.endsWith(".java")).findFirst()
                .map(p.dir::resolve).orElse(null);
    }

    static String[] toArray(JsonNode arr) {
        if (!arr.isArray()) return new String[0];
        String[] r = new String[arr.size()];
        for (int i = 0; i < arr.size(); i++) r[i] = arr.get(i).asText();
        return r;
    }

    // ── Process management ───────────────────────────────────────────────────

    static boolean inheritEnv;   // --inherit-env: every plugin gets every variable, as before 1.0.6

    /** Starts one process; {@code pluginDir} is null for the kernel, the only one that gets every variable. */
    static Process spawn(String name, Path pluginDir, File workDir, File logsDir, boolean interactive, String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(Jbang.cmd(cmd)).directory(workDir);
        if (!dotEnv.isEmpty()) pb.environment().putAll(dotEnv);
        pb.environment().put("MK8_LOGS_DIR", logsDir.getAbsolutePath());   // where logs/system.log is (dashboard)
        if (mk8RootDir != null) pb.environment().put("MK8_ROOT", mk8RootDir.toString());
        if (appProjectDir != null) pb.environment().put("MK8_APP_DIR", appProjectDir.toString());
        if (controlToken != null) pb.environment().put("MK8_CONTROL_TOKEN", controlToken);
        if (controlPath != null) pb.environment().put("MK8_CONTROL_FILE", controlPath.toString());
        if (pluginDir != null) {
            Map<String, String> all = new HashMap<>(pb.environment());
            Map<String, String> own = PluginEnv.of(pluginDir, all, inheritEnv, logsDir.getAbsolutePath());
            String warning = PluginEnv.warning(pluginDir, all, own);
            if (warning != null) System.out.println(warning);
            pb.environment().keySet().retainAll(own.keySet());
        }
        if (interactive) {
            pb.inheritIO();
        } else {
            File log = new File(logsDir, name + ".log");
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log)).redirectErrorStream(true);
        }
        Process p = pb.start();
        children.add(p);
        System.out.printf("[BOOT] Launched %-14s (pid=%-6d) %s%n",
                name, p.pid(), interactive ? "[interactive]" : "→ logs/" + name + ".log");
        return p;
    }

    static final int PREBUILD_ATTEMPTS = 3;   // a fresh JBang cache file can be briefly locked (e.g. by antivirus on Windows)

    static void prebuild(Path file, File logsDir) throws Exception {
        System.out.println("[BOOT] Pre-building " + file.getFileName() + "...");
        int exit = -1;
        for (int attempt = 1; attempt <= PREBUILD_ATTEMPTS && exit != 0; attempt++) {
            if (attempt > 1) sleep(1000L * attempt);
            exit = new ProcessBuilder(Jbang.cmd("jbang", "build", file.getFileName().toString()))
                    .directory(file.getParent().toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(new File(logsDir, "prebuild.log")))
                    .start().waitFor();
        }
        if (exit != 0)
            System.out.println("[BOOT] WARNING: pre-build of " + file.getFileName() + " exited with code "
                    + exit + " — see logs/prebuild.log");
    }

    static void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
}
