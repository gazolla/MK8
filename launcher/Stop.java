///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//SOURCES ../kernel/KernelSocket.java
//SOURCES ../kernel/ProcessTree.java
//SOURCES App.java

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;

/**
 * Stop — stops the MK8 application running on this kernel socket (MK8_SOCKET) and removes the socket.
 *
 * Primary path: Boot records its pid next to the socket (KernelSocket.pidFile); Stop ends that
 * process with its whole tree (kernel, plugins, on-demand children) — only that system, on any OS.
 * Fallback (no pid file, or Boot already dead with its plugins still running): kill processes whose
 * command line names an entry point of the application, discovered from the plugin.json "launch" blocks. Windows
 * hides command lines from the JDK, so there they are read from WMI.
 *
 * Usage: jbang mk8 stop [<app>] — acts on the system of the current MK8_SOCKET.
 * Usage: jbang Stop.java
 */
public class Stop {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final Path SOCKET = Path.of(KernelSocket.PATH);

    static String[] stopArgs = new String[0];

    public static void main(String[] args) throws Exception {
        stopArgs = args;
        System.out.println("[STOP] Stopping the system on " + SOCKET + "...");

        Path pidFile = KernelSocket.pidFile(SOCKET);
        long killed = Files.exists(pidFile) ? stopBootTree(pidFile) : stopByCommandLine();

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

    /** Ends the recorded Boot process and all its descendants. */
    static long stopBootTree(Path pidFile) throws Exception {
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        Files.deleteIfExists(pidFile);
        var boot = ProcessHandle.of(pid).filter(ProcessHandle::isAlive);
        if (boot.isEmpty()) {
            System.out.println("[STOP] Boot pid " + pid + " is not running (stale pid file removed).");
            return 0;
        }
        long count = 1 + boot.get().descendants().count();
        System.out.println("[STOP] Stopping Boot pid=" + pid + " and " + (count - 1) + " descendant process(es)...");
        ProcessTree.stop(boot.get(), 5_000);
        return count;
    }

    static long stopByCommandLine() {
        Path root = projectRoot();
        Set<String> patterns = discoverPatterns(root);
        Map<Long, String> windows = windowsCommandLines();
        long self = ProcessHandle.current().pid();

        return ProcessHandle.allProcesses()
            .filter(p -> p.pid() != self)
            .map(p -> Map.entry(p, commandLine(p, windows)))
            .filter(e -> patterns.stream().anyMatch(e.getValue()::contains))
            .peek(e -> System.out.printf("[STOP] Killing pid=%-6d  %s%n", e.getKey().pid(), shortCmd(e.getValue(), patterns)))
            .peek(e -> e.getKey().destroyForcibly())
            .count();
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
     * Windows hides other processes' command lines from the JDK, so an orphaned application (its Boot died,
     * no pid file) would go unseen; WMI has them. Empty map elsewhere or if WMI cannot be read.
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

    /** Reads all plugin.json "launch.command" arrays and collects .java filenames. */
    static Set<String> discoverPatterns(Path root) {
        Set<String> patterns = new LinkedHashSet<>();
        patterns.add("Kernel.java"); // always present — no plugin.json boot entry
        patterns.add("Kernel.jar");
        patterns.add("Agent.java");  // structural agent runtime (shared, launched per persona)
        patterns.add("Boot.java");   // the launcher — not a plugin (jbang Boot.java --dev)
        patterns.add("Boot.jar");
        patterns.add("Start.java");  // interactive entry point (thin wrapper over Boot)
        patterns.add("Start.jar");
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
                                patterns.add(name);
                                patterns.add(name.replace(".java", ".jar"));
                            }
                        }
                    } catch (Exception ignored) {}
                });
        } catch (Exception ignored) {}
        return patterns;
    }

    static String shortCmd(String cmd, Set<String> patterns) {
        return patterns.stream().filter(cmd::contains).findFirst().orElse(
            cmd.length() > 60 ? cmd.substring(0, 60) + "…" : cmd);
    }

    /**
     * Where to look for entry points when Boot's pid is gone: the named application (--app, or the
     * one the current directory is in), else every application under projects/.
     */
    static Path projectRoot() {
        Path root = App.mk8Root(Path.of(System.getProperty("user.dir")));
        if (root == null) return Path.of(System.getProperty("user.dir"));
        try { return App.dir(root, stopArgs); } catch (IllegalArgumentException e) { return root.resolve("projects"); }
    }
}
