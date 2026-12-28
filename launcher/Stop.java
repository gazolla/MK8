///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../kernel/ProcessTree.java
//SOURCES App.java
//SOURCES DevClient.java

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;

/**
 * Stop — stops the MK8 application running on this kernel socket (MK8_SOCKET) and removes the socket.
 *
 * Primary path: Boot records its pid next to the socket (KernelSocket.pidFile); Stop ends that
 * process with its whole tree (kernel, plugins, on-demand children) — only that system, on any OS.
 * The file outlives a crash, and the system reuses pids: a process that started after the file was
 * written is not the Boot that wrote it, and is left alone.
 *
 * Fallback (no pid file, or Boot dead with the rest still running): the kernel listening on this
 * socket, and the plugins that kernel names. The kernel is the one that started just before the
 * socket file was made; when that does not point to exactly one process, nothing is stopped.
 *
 * Usage: jbang mk8 stop — acts on the system of the current MK8_SOCKET, whatever its application.
 */
public class Stop {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final Path SOCKET = Path.of(KernelSocket.PATH);

    /** From a kernel's start to its socket: a second or two, more on a slow machine. */
    static final long KERNEL_START_MS = 10_000;
    /** How finely the clocks compared here agree (Linux counts process starts in ticks since boot). */
    static final long CLOCK_MS = 2_000;

    public static void main(String[] args) throws Exception {
        System.setProperty("mk8.logging.redirected", "true");     // a command for people: no log timestamps
        System.out.println("[STOP] Stopping the system on " + SOCKET + "...");

        Path pidFile = KernelSocket.pidFile(SOCKET);
        long killed = Files.exists(pidFile) ? stopBootTree(pidFile) : 0;
        if (killed == 0 && KernelSocket.isAlive(SOCKET)) killed = stopKernelOn(SOCKET, KERNEL_START_MS);

        if (KernelSocket.isAlive(SOCKET)) {
            System.out.println("[STOP] A kernel is still listening at " + SOCKET + " — socket left in place.");
            System.exit(1);
        }
        if (Files.deleteIfExists(SOCKET))
            System.out.println("[STOP] Removed " + SOCKET);

        if (killed == 0)
            System.out.println("[STOP] No MK8 processes found.");
        else
            System.out.println("[STOP] Stopped " + killed + " process(es). Done.");
    }

    /** Ends the recorded Boot process and all its descendants; 0 when that Boot is gone. */
    static long stopBootTree(Path pidFile) throws Exception {
        String recorded = Files.readString(pidFile).strip();
        long writtenMs = Files.getLastModifiedTime(pidFile).toMillis();
        Files.deleteIfExists(pidFile);
        var boot = recorded.matches("\\d{1,18}")
                ? ProcessHandle.of(Long.parseLong(recorded)).filter(ProcessHandle::isAlive).filter(p -> startedBy(p, writtenMs))
                : Optional.<ProcessHandle>empty();
        if (boot.isEmpty()) {
            System.out.println("[STOP] Boot pid " + recorded + " is not running (stale pid file removed).");
            return 0;
        }
        long count = 1 + boot.get().descendants().count();
        System.out.println("[STOP] Stopping Boot pid=" + recorded + " and " + (count - 1) + " descendant process(es)...");
        ProcessTree.stop(boot.get(), 5_000);
        return count;
    }

    /** Whether the process already ran at {@code whenMs}; false when the system does not say (not ours). */
    static boolean startedBy(ProcessHandle p, long whenMs) {
        return p.info().startInstant().map(i -> i.toEpochMilli() <= whenMs + CLOCK_MS).orElse(false);
    }

    /** Ends the kernel listening on {@code socket} and the plugins connected to it. */
    static long stopKernelOn(Path socket, long startMs) throws Exception {
        long boundMs = Files.getLastModifiedTime(socket).toMillis();
        Map<Long, String> windows = windowsCommandLines();
        List<ProcessHandle> kernels = ProcessHandle.allProcesses()
                .filter(p -> isKernel(p, commandLine(p, windows)))
                .filter(p -> startedBy(p, boundMs) && !startedBy(p, boundMs - startMs - CLOCK_MS))
                .toList();
        if (kernels.size() != 1) {
            System.out.println("[STOP] A kernel answers, but its process could not be told for sure"
                    + (kernels.isEmpty() ? "" : " (candidates: pid " + String.join(", ", kernels.stream().map(p -> "" + p.pid()).toList()) + ")")
                    + ": nothing was stopped. End it where it was started.");
            return 0;
        }
        // The kernel goes first: it would restart the plugins. Most leave with it; one that keeps a
        // server open (the dashboard) does not.
        Set<String> entries = discoverPatterns(projects());
        List<ProcessHandle> all = new ArrayList<>(kernels);
        for (long pid : connectedPlugins())
            ProcessHandle.of(pid).filter(p -> entries.stream().anyMatch(commandLine(p, windows)::contains)).ifPresent(all::add);
        System.out.println("[STOP] No launcher to stop: ending the kernel, pid=" + kernels.getFirst().pid() + " and " + (all.size() - 1) + " plugin(s)...");
        ProcessTree.stop(kernels.getFirst(), 3_000);
        ProcessTree.stopAll(all, 5_000);
        return all.size();
    }

    /** The JVM running Kernel.java — not a program that has the name among its arguments. */
    static boolean isKernel(ProcessHandle p, String commandLine) {
        String exe = p.info().command().orElse("").replace('\\', '/');
        exe = exe.substring(exe.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        return (exe.equals("java") || exe.equals("java.exe")) && commandLine.contains("Kernel.jar");
    }

    /** The pids the kernel knows (system.plugin.list); empty when it does not answer. */
    static List<Long> connectedPlugins() {
        String corr = UUID.randomUUID().toString();
        List<Long> pids = new ArrayList<>();
        try (DevClient c = DevClient.connect("mk8-stop", List.of())) {
            KernelEvent ev = c.request(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"system.plugin.list\"}", "mk8-stop", corr, null),
                    5_000, e -> corr.equals(e.correlationId()));
            if (ev != null && ev.type().equals("capability.result"))
                for (JsonNode p : MAPPER.readTree(MAPPER.readTree(ev.payload()).path("result").asText()))
                    if (p.path("alive").asBoolean()) pids.add(p.path("pid").asLong());
        } catch (Exception e) {
            System.out.println("[STOP] The kernel did not list its plugins: " + e.getMessage());
        }
        return pids;
    }

    /** A process's command line: from the JDK where the OS gives it, else from WMI (Windows), else command + args. */
    static String commandLine(ProcessHandle p, Map<Long, String> windows) {
        String cmd = p.info().commandLine().orElse("");
        if (!cmd.isEmpty()) return cmd;
        cmd = windows.getOrDefault(p.pid(), "");
        if (!cmd.isEmpty()) return cmd;
        return p.info().command().orElse("") + " " + String.join(" ", p.info().arguments().orElse(new String[0]));
    }

    /**
     * Windows hides other processes' command lines from the JDK, so a kernel whose Boot died would go
     * unseen; WMI has them. Empty map elsewhere or if WMI cannot be read.
     */
    static Map<Long, String> windowsCommandLines() {
        Map<Long, String> lines = new HashMap<>();
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return lines;
        try {
            Process ps = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command",
                    "Get-CimInstance Win32_Process | ForEach-Object { [string]$_.ProcessId + [char]9 + $_.CommandLine }")
                    .redirectErrorStream(true).start();
            ps.getOutputStream().close();
            for (String line : new String(ps.getInputStream().readAllBytes()).split("\\R")) {
                int tab = line.indexOf('\t');
                if (tab > 0) try { lines.put(Long.parseLong(line.substring(0, tab).strip()), line.substring(tab + 1)); }
                             catch (NumberFormatException ignored) {}
            }
            ps.waitFor();
        } catch (Exception e) {
            System.out.println("[STOP] Could not read command lines from WMI: " + e.getMessage());
        }
        return lines;
    }

    /** The entry points of the plugins under {@code root}, from every plugin.json "launch.command". */
    static Set<String> discoverPatterns(Path root) {
        Set<String> patterns = new LinkedHashSet<>();
        patterns.add("Agent.jar");  // the agents' shared runtime
        try {
            Files.walk(root)
                .filter(p -> p.getFileName().toString().equals("plugin.json"))
                .sorted()
                .forEach(pf -> {
                    try {
                        JsonNode launch = MAPPER.readTree(pf.toFile()).path("launch");
                        if (launch.isMissingNode()) return;
                        JsonNode cmd = launch.path("command");
                        if (!cmd.isArray()) return;
                        for (JsonNode arg : cmd) {
                            String s = arg.asText();
                            if (s.endsWith(".java")) {
                                String name = Path.of(s).getFileName().toString();
                                patterns.add(name.replace(".java", ".jar"));
                            }
                        }
                    } catch (Exception ignored) {}
                });
        } catch (Exception ignored) {}
        return patterns;
    }

    /** The applications of this MK8 (their plugins' entry points tell a plugin from a reused pid). */
    static Path projects() {
        Path here = Path.of(System.getProperty("user.dir")), root = App.mk8Root(here);
        return root == null ? here : root.resolve("projects");
    }
}
