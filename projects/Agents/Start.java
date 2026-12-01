///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../helpers/BootHelper.java

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Start — Boot runner for the Agents project (shared agent runtime demo on MK8).
 *
 * Launches the Kernel with the full interceptor stack, starts the structural
 * agent runtime (../../agent/Agent.java) pointed at the assistant persona, then
 * hands control to the Console with inherited IO. Exits when the user types /quit.
 *
 *   jbang projects/Agents/Start.java   (from project root)
 *   jbang Start.java                   (from projects/Agents/)
 *
 * The agent runtime is shared/structural (MK8/agent/); each persona under
 * agents/<name>/ is pure config (plugin.json + .md). We launch the runtime with
 * the persona directory as its working dir and "." as its argument.
 *
 * Logs:
 *   logs/kernel.log    — kernel stdout/stderr
 *   logs/assistant.log — agent stdout/stderr
 */
public class Start {

    private static final Path SOCKET_PATH     = Path.of(KernelSocket.PATH);
    private static final long AGENT_WARMUP_MS = 2_000;

    private static final List<Process> bg = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path root       = BootHelper.findOrDownloadRoot(args);
        Path projectDir = root.resolve("projects/Agents");

        File kernelDir    = root.resolve("kernel").toFile();
        File agentEntry   = root.resolve("agent/Agent.java").toFile();
        File personaDir   = projectDir.resolve("agents/assistant").toFile();
        File consoleDir   = projectDir.resolve("console").toFile();
        File logsDir      = projectDir.resolve("logs").toFile();
        File kernelLog    = new File(logsDir, "kernel.log");
        File assistantLog = new File(logsDir, "assistant.log");

        Files.createDirectories(logsDir.toPath());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> BootHelper.cleanup(bg, SOCKET_PATH)));

        int exitCode = 0;
        try {
            KernelSocket.claim(SOCKET_PATH);   // refuses a live kernel, removes a stale socket

            System.out.println("[BOOT] Starting Kernel...");
            BootHelper.launchBackground(bg, kernelDir, kernelLog,
                    "jbang", "Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projectDir.toFile().getAbsolutePath(),
                    "IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor", "BlackboardInterceptor", "LogInterceptor");
            BootHelper.waitForKernel(SOCKET_PATH, BootHelper.KERNEL_READY_MS);

            System.out.println("[BOOT] Starting Assistant (structural runtime + persona) in the background...");
            // Working dir = persona dir, arg "." → AgentCore loads ./plugin.json and ./*.md
            BootHelper.launchBackground(bg, personaDir, assistantLog,
                    "jbang", agentEntry.getAbsolutePath(), ".");
            Thread.sleep(AGENT_WARMUP_MS);

            System.out.println("[BOOT] Starting Console...\n");
            exitCode = BootHelper.runInteractive(bg, consoleDir, "jbang", "ConsolePlugin.java");

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exitCode = 1;
        } catch (Exception e) {
            System.err.println("[BOOT] Boot failed: " + e.getMessage());
            exitCode = 1;
        } finally {
            BootHelper.cleanup(bg, SOCKET_PATH);
        }
        if (exitCode != 0) System.exit(exitCode);
    }
}
