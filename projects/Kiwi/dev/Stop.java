///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//SOURCES ../../../kernel/KernelSocket.java
//SOURCES ../../../kernel/ProcessTree.java

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;

/**
 * Stop — stops the Kiwi system on this kernel socket (MK8_SOCKET) and removes the socket.
 *
 * Primary path: Boot records its pid next to the socket (KernelSocket.pidFile); Stop ends that
 * process with its whole tree (kernel, plugins, on-demand children) — only that system, on any OS.
 * Fallback (no pid file, e.g. a boot from an older version): kill processes whose command line
 * names a Kiwi entry point, discovered from the plugin.json "launch" blocks — this needs readable
 * command lines, which Windows does not provide.
 *
 * Works from any directory (projects/Kiwi/ or projects/Kiwi/dev/).
 * Usage: jbang Stop.java
 */
public class Stop {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final Path SOCKET = Path.of(KernelSocket.PATH);

    public static void main(String[] args) throws Exception {
        System.out.println("[STOP] Stopping Kiwi...");

        Path pidFile = KernelSocket.pidFile(SOCKET);
        long killed = Files.exists(pidFile) ? stopBootTree(pidFile) : stopByCommandLine();

        if (KernelSocket.isAlive(SOCKET)) {
            System.out.println("[STOP] A kernel is still listening at " + SOCKET + " — socket left in place.");
            System.exit(1);
        }
        if (Files.deleteIfExists(SOCKET))
            System.out.println("[STOP] Removed " + SOCKET);

        if (killed == 0)
            System.out.println("[STOP] No Kiwi processes found.");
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

        return ProcessHandle.allProcesses()
            .filter(p -> {
                String cmd = p.info().commandLine().orElse("");
                if (cmd.isEmpty()) {
                    String c = p.info().command().orElse("");
                    String[] procArgs = p.info().arguments().orElse(new String[0]);
                    cmd = c + " " + String.join(" ", procArgs);
                }
                final String finalCmd = cmd;
                return patterns.stream().anyMatch(finalCmd::contains);
            })
            .peek(p -> {
                String cmd = p.info().commandLine().orElse("");
                if (cmd.isEmpty()) {
                    String c = p.info().command().orElse("");
                    String[] procArgs = p.info().arguments().orElse(new String[0]);
                    cmd = c + " " + String.join(" ", procArgs);
                }
                System.out.printf("[STOP] Killing pid=%-6d  %s%n",
                    p.pid(), shortCmd(cmd, patterns));
            })
            .peek(ProcessHandle::destroyForcibly)
            .count();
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

    static Path projectRoot() {
        Path dir = Path.of(System.getProperty("user.dir"));
        return dir.getFileName().toString().equals("dev") ? dir.getParent() : dir;
    }
}
