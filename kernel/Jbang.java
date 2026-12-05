// Shared file — included via //SOURCES by Kernel.java and helpers/BootHelper.java. No JBang header.

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Jbang — makes a {@code jbang ...} command line runnable by {@link ProcessBuilder} on every OS.
 *
 * On Windows the jbang launcher is {@code jbang.cmd}, which ProcessBuilder does not resolve
 * from a bare {@code jbang} (CreateProcess error=2). Any other command is returned unchanged.
 *
 * Pacing (Windows): {@code jbang.cmd} writes to {@code <jbang cache>/%RANDOM%.jbang.tmp}, and cmd
 * seeds %RANDOM% from the clock in seconds — two jbang runs started in the same second get the same
 * file and the loser exits ("file in use by another process") before it starts. So {@link #cmd}
 * of a jbang command first waits until the last jbang start on this machine — by any process: a
 * kernel, a Boot, the installer, another instance — is at least LAUNCH_GAP_MS old. The last start
 * time lives in a stamp file next to those temp files, read and written under a file lock. Every
 * launcher gets this by building its command with {@link #cmd}; nobody paces by hand.
 */
final class Jbang {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase().contains("win");

    /** More than one second: launches in different seconds get different %RANDOM% names. */
    static final long LAUNCH_GAP_MS = 1100;
    static final String STAMP = "mk8-launch.stamp";
    private static long lastLaunchMs = 0;            // fallback when the stamp file is unusable

    private Jbang() {}

    /** The launcher command for {@code cmd}; for a jbang command on Windows, after pacing. */
    static String[] cmd(String... cmd) {
        if (!WINDOWS || cmd.length == 0 || !"jbang".equals(cmd[0])) return cmd;
        pace(cacheDir());
        String[] out = cmd.clone();
        out[0] = "jbang.cmd";
        return out;
    }

    /** Where jbang.cmd puts its temp files (JBANG_CACHE_DIR, else JBANG_DIR/cache, else ~/.jbang/cache). */
    static Path cacheDir() {
        String cache = System.getenv("JBANG_CACHE_DIR");
        if (cache != null && !cache.isBlank()) return Path.of(cache);
        String dir = System.getenv("JBANG_DIR");
        return (dir != null && !dir.isBlank() ? Path.of(dir) : Path.of(System.getProperty("user.home"), ".jbang"))
                .resolve("cache");
    }

    /** Waits until the last jbang start recorded in {@code dir} is LAUNCH_GAP_MS old, then records this one. */
    static synchronized void pace(Path dir) {
        try {
            Files.createDirectories(dir);
            try (FileChannel ch = FileChannel.open(dir.resolve(STAMP), StandardOpenOption.CREATE,
                         StandardOpenOption.READ, StandardOpenOption.WRITE);
                 var lock = ch.lock()) {
                ByteBuffer b = ByteBuffer.allocate(Long.BYTES);
                long last = ch.read(b, 0) == Long.BYTES ? b.flip().getLong() : 0;
                sleepUntilGap(last);
                b.clear().putLong(System.currentTimeMillis()).flip();
                ch.write(b, 0);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {                       // no stamp file: pace this process at least
            try { sleepUntilGap(lastLaunchMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
        lastLaunchMs = System.currentTimeMillis();
    }

    private static void sleepUntilGap(long lastMs) throws InterruptedException {
        long wait = LAUNCH_GAP_MS - (System.currentTimeMillis() - lastMs);
        if (wait > 0 && wait <= LAUNCH_GAP_MS) Thread.sleep(wait);   // a stamp in the future (clock change) is ignored
    }
}
