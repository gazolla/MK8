///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../helpers/BootHelper.java

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Start — Boot runner for the SupervisorProject crash/restart demo.
 *
 * Launches the Kernel with IdempotencyInterceptor, CapabilityInterceptor and
 * PluginInterceptor (which now owns crash detection + auto-restart), starts the idle
 * Heartbeat in the background, then runs Chaos in the foreground. Chaos kills the
 * Heartbeat to simulate a crash and verifies the PluginInterceptor revives it, then
 * exercises the manual system.plugin.restart capability. After Chaos exits, the
 * Heartbeat log is printed so the restarts are visible.
 *
 * Can be invoked from any working directory:
 *   jbang projects/SupervisorProject/Start.java   (from project root)
 *   jbang Start.java                              (from projects/SupervisorProject/)
 *
 * Logs:
 *   logs/start.log     — this runner + Chaos output (tee'd to terminal)
 *   logs/kernel.log    — kernel stdout/stderr
 *   logs/heartbeat.log — heartbeat stdout/stderr (shows each (re)start)
 */
public class Start {

    private static final Path SOCKET_PATH         = Path.of(KernelSocket.PATH);
    private static final long HEARTBEAT_WARMUP_MS = 1_000;
    private static final long DRAIN_MS            = 800;

    private static final List<Process> bg = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path root    = BootHelper.findOrDownloadRoot(args);
        Path projDir = root.resolve("projects/SupervisorProject");

        File kernelDir    = root.resolve("kernel").toFile();
        File heartbeatDir = projDir.resolve("heartbeat").toFile();
        File chaosDir     = projDir.resolve("chaos").toFile();
        File logsDir      = projDir.resolve("logs").toFile();
        File startLog     = new File(logsDir, "start.log");
        File kernelLog    = new File(logsDir, "kernel.log");
        File heartbeatLog = new File(logsDir, "heartbeat.log");

        Files.createDirectories(logsDir.toPath());
        BootHelper.setupLogging(startLog);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> BootHelper.cleanup(bg, SOCKET_PATH)));

        int exitCode = 0;
        try {
            KernelSocket.claim(SOCKET_PATH);   // refuses a live kernel, removes a stale socket

            System.out.println("=======================================================");
            System.out.println("     MK8 SupervisorProject — Crash / Auto-restart       ");
            System.out.println("     Idempotency + Capability + PluginInterceptor           ");
            System.out.println("=======================================================\n");

            System.out.println("[BOOT] Starting Kernel (IdempotencyInterceptor CapabilityInterceptor PluginInterceptor)...");
            BootHelper.launchBackground(bg, kernelDir, kernelLog,
                    "jbang", "Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projDir.toFile().getAbsolutePath(),
                    "IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor", "LogInterceptor");
            BootHelper.waitForKernel(SOCKET_PATH, BootHelper.KERNEL_READY_MS);

            System.out.println("[BOOT] Starting Heartbeat in the background...");
            BootHelper.launchBackground(bg, heartbeatDir, heartbeatLog, "jbang", "Heartbeat.java");
            Thread.sleep(HEARTBEAT_WARMUP_MS);

            System.out.println("[BOOT] Starting Chaos in the foreground...\n");
            exitCode = BootHelper.streamForeground(chaosDir, "jbang", "Chaos.java");
            System.out.println("\n[BOOT] Chaos finished (exit=" + exitCode + ").");

            Thread.sleep(DRAIN_MS);
            BootHelper.printLog(heartbeatLog);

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
