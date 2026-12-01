///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../helpers/BootHelper.java

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Start — Boot runner for the LogStorm load test project.
 *
 * Spawns Kernel + LogEmitter in the background, then runs the JavaFX Dashboard
 * in the foreground. ProcessorTools are on-demand — PluginInterceptor spawns them
 * automatically when the first log arrives after the user hits Play.
 *
 * Can be invoked from any working directory:
 *   jbang projects/LogStorm/Start.java
 *   jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/LogStorm/Start.java
 */
public class Start {

    final Path SOCKET_PATH = Path.of(KernelSocket.PATH);
    final List<Process> bg = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        new Start().boot(args);
    }

    void boot(String[] args) throws Exception {
        Path root    = BootHelper.findOrDownloadRoot(args);
        Path projDir = root.resolve("projects/LogStorm");

        File kernelDir    = root.resolve("kernel").toFile();
        File emitterDir   = projDir.resolve("log-emitter").toFile();
        File dashboardDir = projDir.resolve("dashboard").toFile();
        File logsDir      = projDir.resolve("logs").toFile();

        Files.createDirectories(logsDir.toPath());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> BootHelper.cleanup(bg, SOCKET_PATH)));

        int exitCode = 0;
        try {
            KernelSocket.claim(SOCKET_PATH);   // refuses a live kernel, removes a stale socket

            System.out.println("[BOOT] Starting Kernel...");
            BootHelper.launchBackground(bg, kernelDir, new File(logsDir, "kernel.log"),
                    "jbang", "Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projDir.toFile().getAbsolutePath(),
                    "IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor", "LogInterceptor");
            BootHelper.waitForKernel(SOCKET_PATH, BootHelper.KERNEL_READY_MS);

            System.out.println("[BOOT] Starting LogEmitter...");
            BootHelper.launchBackground(bg, emitterDir, new File(logsDir, "log-emitter.log"),
                    "jbang", "LogEmitter.java");
            Thread.sleep(1_000);

            System.out.println("[BOOT] Opening Dashboard...\n");
            exitCode = BootHelper.runInteractive(bg, dashboardDir, "jbang", "Dashboard.java");

        } catch (Exception e) {
            System.err.println("[BOOT] Boot failed: " + e.getMessage());
            exitCode = 1;
        } finally {
            BootHelper.cleanup(bg, SOCKET_PATH);
        }
        if (exitCode != 0) System.exit(exitCode);
    }
}
