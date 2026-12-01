///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../helpers/BootHelper.java

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Start — Boot runner for the InterceptorsProject demo.
 *
 * Launches the Kernel with the full interceptor stack, starts SummaryAgent in the
 * background, then runs DemoRunner in the foreground to validate the full pipeline.
 *
 * Can be invoked from any working directory:
 *   jbang projects/InterceptorsProject/Start.java   (from project root)
 *   jbang Start.java                                (from projects/InterceptorsProject/)
 *
 * Logs:
 *   logs/start.log         — this runner + DemoRunner output (tee'd to terminal)
 *   logs/kernel.log        — kernel stdout/stderr
 *   logs/summary-agent.log — summary-agent stdout/stderr
 */
public class Start {

    private static final Path SOCKET_PATH     = Path.of(KernelSocket.PATH);
    private static final long AGENT_WARMUP_MS = 1_000;

    private static final List<Process> bg = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path root    = BootHelper.findOrDownloadRoot(args);
        Path projDir = root.resolve("projects/InterceptorsProject");

        File kernelDir       = root.resolve("kernel").toFile();
        File summaryAgentDir = projDir.resolve("summary-agent").toFile();
        File demoRunnerDir   = projDir.resolve("demo-runner").toFile();
        File logsDir         = projDir.resolve("logs").toFile();
        File startLog        = new File(logsDir, "start.log");
        File kernelLog       = new File(logsDir, "kernel.log");
        File summaryAgentLog = new File(logsDir, "summary-agent.log");

        Files.createDirectories(logsDir.toPath());
        BootHelper.setupLogging(startLog);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> BootHelper.cleanup(bg, SOCKET_PATH)));

        int exitCode = 0;
        try {
            KernelSocket.claim(SOCKET_PATH);   // refuses a live kernel, removes a stale socket

            System.out.println("=======================================================");
            System.out.println("          MK8 MicroKernel — Boot Runner                ");
            System.out.println("=======================================================\n");

            System.out.println("[BOOT] Starting Kernel (Idempotency, Capability, Plugin, Blackboard, Log)...");
            BootHelper.launchBackground(bg, kernelDir, kernelLog,
                    "jbang", "Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projDir.toFile().getAbsolutePath(),
                    "IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor", "BlackboardInterceptor", "LogInterceptor");
            BootHelper.waitForKernel(SOCKET_PATH, BootHelper.KERNEL_READY_MS);

            System.out.println("[BOOT] Starting SummaryAgent in the background...");
            BootHelper.launchBackground(bg, summaryAgentDir, summaryAgentLog, "jbang", "SummaryAgent.java");
            Thread.sleep(AGENT_WARMUP_MS);

            System.out.println("[BOOT] Executing DemoRunner in the foreground...\n");
            exitCode = BootHelper.streamForeground(demoRunnerDir, "jbang", "DemoRunner.java");
            System.out.println("\n[BOOT] DemoRunner finished with exit code: " + exitCode);

        } catch (InterruptedException e) {
            System.out.println("\n[BOOT] Interrupted.");
            Thread.currentThread().interrupt();
            exitCode = 1;
        } catch (Exception e) {
            System.err.println("\n[BOOT] Boot failed: " + e.getMessage());
            exitCode = 1;
        } finally {
            BootHelper.cleanup(bg, SOCKET_PATH);
        }
        if (exitCode != 0) System.exit(exitCode);
    }
}
