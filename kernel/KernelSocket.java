// Shared file — included via //SOURCES (transitively through KernelEvent.java, or directly by
// launchers that do not use Jackson). No JBang header, no dependencies.

import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;

/**
 * KernelSocket — the single rule for where the kernel socket lives and whether it is in use.
 *
 * Path resolution (first match wins):
 *   1. system property  -Dmk8.socket=/path/kernel.sock
 *   2. environment      MK8_SOCKET=/path/kernel.sock   (inherited by every child process, so a
 *                       kernel started on a private socket hands it to the plugins it spawns)
 *   3. default          /tmp/mk8/kernel.sock
 *
 * A socket file can outlive its kernel (SIGKILL, power loss). {@link #isAlive} tells a live kernel
 * from such a stale file; {@link #claim} is what every starter calls before launching a kernel.
 */
final class KernelSocket {

    static final String DEFAULT = "/tmp/mk8/kernel.sock";

    static final String PATH = System.getProperty("mk8.socket",
            Optional.ofNullable(System.getenv("MK8_SOCKET")).filter(s -> !s.isBlank()).orElse(DEFAULT));

    private KernelSocket() {}

    /** true when a kernel accepts connections at {@code socket}; false when absent or stale. */
    static boolean isAlive(Path socket) {
        if (!Files.exists(socket)) return false;
        try (SocketChannel ignored = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Makes {@code socket} available for a new kernel: removes a stale file left by a dead kernel,
     * and refuses (IllegalStateException) when a live kernel already listens there — starting a
     * second one would silently take over its socket.
     */
    static void claim(Path socket) throws IOException {
        if (isAlive(socket))
            throw new IllegalStateException("another MK8 kernel is already listening at " + socket);
        if (Files.deleteIfExists(socket))
            System.err.println("[MK8] Removed stale kernel socket left by a previous run: " + socket);
        restrictParentDir(socket);
    }

    /** Best-effort 0700 on parent directory (POSIX); no-op on Windows. */
    static void restrictParentDir(Path socket) {
        try {
            Path parent = socket.getParent();
            if (parent != null && Files.isDirectory(parent))
                Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"));
        } catch (Exception ignored) {}
    }

    /** Best-effort 0600 on the socket file (POSIX); no-op on Windows. */
    static void restrictSocket(Path socket) {
        try {
            if (Files.exists(socket))
                Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
        } catch (Exception ignored) {}
    }

    /**
     * File next to the socket where a launcher records its own pid ("&lt;socket&gt;.pid"), so a stop
     * tool can end exactly the system on that socket — command lines of other processes are not
     * readable on every OS (Windows).
     */
    static Path pidFile(Path socket) {
        return socket.resolveSibling(socket.getFileName() + ".pid");
    }

    /** Waits until a kernel accepts connections at {@code socket}; false on timeout. */
    static boolean awaitAlive(Path socket, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (isAlive(socket)) return true;
            Thread.sleep(100);
        }
        return false;
    }
}
