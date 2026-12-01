///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../helpers/BootHelper.java

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Start — Boot runner for the PluginProject producer/consumer demo.
 *
 * Launches the Kernel with only the PluginInterceptor interceptor, starts Consumer
 * in the background, then runs Producer in the foreground. After the Producer
 * finishes, prints the Consumer log so both outputs are visible together.
 *
 * Can be invoked from any working directory:
 *   jbang projects/PluginProject/Start.java   (from project root)
 *   jbang Start.java                          (from projects/PluginProject/)
 *
 * Logs:
 *   logs/start.log    — this runner + Producer output (tee'd to terminal)
 *   logs/kernel.log   — kernel stdout/stderr
 *   logs/consumer.log — consumer stdout/stderr
 */
public class Start {

    private static final Path   SOCKET_PATH        = Path.of(KernelSocket.PATH);
    private static final long   CONSUMER_WARMUP_MS = 1_000;
    private static final long   CONSUMER_DRAIN_MS  = 800;

    private static final List<Process> bg = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path root    = BootHelper.findOrDownloadRoot(args);
        Path projDir = root.resolve("projects/PluginProject");

        File kernelDir   = root.resolve("kernel").toFile();
        File consumerDir = projDir.resolve("consumer").toFile();
        File producerDir = projDir.resolve("producer").toFile();
        File logsDir     = projDir.resolve("logs").toFile();
        File startLog    = new File(logsDir, "start.log");
        File kernelLog   = new File(logsDir, "kernel.log");
        File consumerLog = new File(logsDir, "consumer.log");

        Files.createDirectories(logsDir.toPath());
        BootHelper.setupLogging(startLog);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> BootHelper.cleanup(bg, SOCKET_PATH)));

        int exitCode = 0;
        try {
            KernelSocket.claim(SOCKET_PATH);   // refuses a live kernel, removes a stale socket

            System.out.println("=======================================================");
            System.out.println("     MK8 PluginProject — Producer / Consumer            ");
            System.out.println("     Interceptor: PluginInterceptor only                    ");
            System.out.println("=======================================================\n");

            System.out.println("[BOOT] Starting Kernel (PluginInterceptor)...");
            BootHelper.launchBackground(bg, kernelDir, kernelLog,
                    "jbang", "Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projDir.toFile().getAbsolutePath(),
                    "PluginInterceptor", "LogInterceptor");
            BootHelper.waitForKernel(SOCKET_PATH, BootHelper.KERNEL_READY_MS);

            System.out.println("[BOOT] Starting Consumer in the background...");
            BootHelper.launchBackground(bg, consumerDir, consumerLog, "jbang", "Consumer.java");
            Thread.sleep(CONSUMER_WARMUP_MS);

            System.out.println("[BOOT] Starting Producer in the foreground...\n");
            exitCode = BootHelper.streamForeground(producerDir, "jbang", "Producer.java");
            System.out.println("\n[BOOT] Producer finished (exit=" + exitCode + ").");

            Thread.sleep(CONSUMER_DRAIN_MS);
            BootHelper.printLog(consumerLog);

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
