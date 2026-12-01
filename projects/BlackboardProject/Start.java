///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../helpers/BootHelper.java

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Start — Boot runner for the BlackboardProject writer/reader demo.
 *
 * Launches the Kernel with the PluginInterceptor and BlackboardInterceptor, starts
 * the Writer in the background, then runs the Reader in the foreground. The
 * Writer populates the shared blackboard; the Reader — a separate process —
 * reads and queries it back, demonstrating the BlackboardInterceptor as genuine
 * cross-process shared memory. After the Reader finishes, the Writer log is
 * printed so both outputs are visible together.
 *
 * Can be invoked from any working directory:
 *   jbang projects/BlackboardProject/Start.java   (from project root)
 *   jbang Start.java                              (from projects/BlackboardProject/)
 *
 * Logs:
 *   logs/start.log   — this runner + Reader output (tee'd to terminal)
 *   logs/kernel.log  — kernel stdout/stderr
 *   logs/writer.log  — writer stdout/stderr
 */
public class Start {

    private static final Path SOCKET_PATH      = Path.of(KernelSocket.PATH);
    private static final long WRITER_WARMUP_MS = 1_000;
    private static final long WRITER_DRAIN_MS  = 800;

    private static final List<Process> bg = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path root    = BootHelper.findOrDownloadRoot(args);
        Path projDir = root.resolve("projects/BlackboardProject");

        File kernelDir = root.resolve("kernel").toFile();
        File writerDir = projDir.resolve("writer").toFile();
        File readerDir = projDir.resolve("reader").toFile();
        File logsDir   = projDir.resolve("logs").toFile();
        File startLog  = new File(logsDir, "start.log");
        File kernelLog = new File(logsDir, "kernel.log");
        File writerLog = new File(logsDir, "writer.log");

        Files.createDirectories(logsDir.toPath());
        BootHelper.setupLogging(startLog);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> BootHelper.cleanup(bg, SOCKET_PATH)));

        int exitCode = 0;
        try {
            KernelSocket.claim(SOCKET_PATH);   // refuses a live kernel, removes a stale socket

            System.out.println("=======================================================");
            System.out.println("     MK8 BlackboardProject — Writer / Reader            ");
            System.out.println("     Interceptors: PluginInterceptor + BlackboardInterceptor");
            System.out.println("=======================================================\n");

            System.out.println("[BOOT] Starting Kernel (PluginInterceptor BlackboardInterceptor)...");
            BootHelper.launchBackground(bg, kernelDir, kernelLog,
                    "jbang", "Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projDir.toFile().getAbsolutePath(),
                    "PluginInterceptor", "BlackboardInterceptor", "LogInterceptor");
            BootHelper.waitForKernel(SOCKET_PATH, BootHelper.KERNEL_READY_MS);

            System.out.println("[BOOT] Starting Writer in the background...");
            BootHelper.launchBackground(bg, writerDir, writerLog, "jbang", "Writer.java");
            Thread.sleep(WRITER_WARMUP_MS);

            System.out.println("[BOOT] Starting Reader in the foreground...\n");
            exitCode = BootHelper.streamForeground(readerDir, "jbang", "Reader.java");
            System.out.println("\n[BOOT] Reader finished (exit=" + exitCode + ").");

            Thread.sleep(WRITER_DRAIN_MS);
            BootHelper.printLog(writerLog);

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
