///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../helpers/BootHelper.java

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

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

    private static final Path SOCKET_PATH       = Path.of(KernelSocket.PATH);
    private static final long SOCKET_TIMEOUT_MS = 5_000;
    private static final long WRITER_WARMUP_MS  = 1_000;
    private static final long WRITER_DRAIN_MS   = 800;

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
        setupLogging(startLog);
        Runtime.getRuntime().addShutdownHook(new Thread(Start::cleanup));

        try {
            KernelSocket.claim(SOCKET_PATH);   // refuses a live kernel, removes a stale socket

            System.out.println("=======================================================");
            System.out.println("     MK8 BlackboardProject — Writer / Reader            ");
            System.out.println("     Interceptors: PluginInterceptor + BlackboardInterceptor");
            System.out.println("=======================================================\n");

            System.out.println("[BOOT] Starting Kernel (PluginInterceptor BlackboardInterceptor)...");
            launchBackground(kernelDir, kernelLog,
                    "jbang", "Kernel.java",
                    "--logs=" + logsDir.getAbsolutePath(),
                    "--scan=" + projDir.toFile().getAbsolutePath(),
                    "PluginInterceptor", "BlackboardInterceptor", "LogInterceptor");

            waitForSocket();

            System.out.println("[BOOT] Starting Writer in the background...");
            launchBackground(writerDir, writerLog, "jbang", "Writer.java");
            Thread.sleep(WRITER_WARMUP_MS);

            System.out.println("[BOOT] Starting Reader in the foreground...\n");
            int exit = streamForeground(readerDir, "jbang", "Reader.java");
            System.out.println("\n[BOOT] Reader finished (exit=" + exit + ").");

            Thread.sleep(WRITER_DRAIN_MS);
            printLog(writerLog);

        } catch (InterruptedException e) {
            System.out.println("\n[BOOT] Interrupted.");
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("\n[BOOT] Boot failed: " + e.getMessage());
        } finally {
            cleanup();
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static void setupLogging(File logFile) throws IOException {
        var original  = System.out;
        var logStream = new FileOutputStream(logFile, false);
        System.setOut(new PrintStream(new TeeOutputStream(original,  logStream), true));
        System.setErr(new PrintStream(new TeeOutputStream(System.err, logStream), true));
    }

    private static void waitForSocket() throws Exception {
        System.out.print("[BOOT] Waiting for Kernel UDS socket...");
        long start = System.currentTimeMillis();
        while (!Files.exists(SOCKET_PATH)) {
            if (System.currentTimeMillis() - start > SOCKET_TIMEOUT_MS)
                throw new RuntimeException("Kernel socket not ready — check logs/kernel.log");
            System.out.print(".");
            Thread.sleep(250);
        }
        System.out.println(" Connected!\n");
    }

    private static void launchBackground(File dir, File logFile, String... cmd) throws IOException {
        bg.add(new ProcessBuilder(Jbang.cmd(cmd))
                .directory(dir)
                .redirectOutput(ProcessBuilder.Redirect.to(logFile))
                .redirectErrorStream(true)
                .start());
    }

    private static int streamForeground(File dir, String... cmd) throws Exception {
        Process p = new ProcessBuilder(Jbang.cmd(cmd))
                .directory(dir)
                .redirectErrorStream(true)
                .start();
        try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            reader.lines().forEach(System.out::println);
        }
        return p.waitFor();
    }

    private static void printLog(File logFile) {
        System.out.println("\n[BOOT] " + logFile.getName() + ":");
        System.out.println("──────────────────────────────────────────");
        try { Files.readAllLines(logFile.toPath()).forEach(System.out::println); }
        catch (IOException e) { System.err.println("[BOOT] Could not read log: " + e.getMessage()); }
        System.out.println("──────────────────────────────────────────");
    }

    private static synchronized void cleanup() {
        if (bg.isEmpty()) return;
        System.out.println("\n[BOOT] Cleaning up...");
        for (Process p : bg) {
            if (p.isAlive()) {
                try {
                    long pid = p.pid();
                    ProcessTree.stop(p, 3000);   // whole tree: no orphaned JVM behind the jbang shim
                    System.out.println("[BOOT] Terminated PID=" + pid);
                } catch (Exception ignored) {}
            }
        }
        bg.clear();
        try { Files.deleteIfExists(SOCKET_PATH); } catch (Exception ignored) {}
        System.out.println("[BOOT] Shutdown complete.");
    }

    private static final class TeeOutputStream extends OutputStream {
        private final OutputStream a, b;

        TeeOutputStream(OutputStream a, OutputStream b) { this.a = a; this.b = b; }

        @Override public void write(int x) throws IOException { a.write(x); b.write(x); }

        @Override public void write(byte[] buf, int off, int len) throws IOException {
            a.write(buf, off, len); b.write(buf, off, len);
        }

        @Override public void flush() throws IOException { a.flush(); b.flush(); }
    }
}
