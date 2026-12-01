// Shared file — included via //SOURCES by Kernel.java and helpers/BootHelper.java. No JBang header.

/**
 * Jbang — makes a {@code jbang ...} command line runnable by {@link ProcessBuilder} on every OS.
 *
 * On Windows the jbang launcher is {@code jbang.cmd}, which ProcessBuilder does not resolve
 * from a bare {@code jbang} (CreateProcess error=2). Any other command is returned unchanged.
 *
 * {@link #pace()}: two jbang runs started at the same instant collide on JBang's cache on Windows
 * ("file in use by another process") and the loser exits before it starts. Every launcher of this
 * process — Boot, and the kernel's on-demand spawns — calls it right before starting one.
 */
final class Jbang {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase().contains("win");

    static final long LAUNCH_GAP_MS = 800;
    private static long lastLaunchMs = 0;

    private Jbang() {}

    /** Waits so that launches from this process are at least LAUNCH_GAP_MS apart. */
    static synchronized void pace() throws InterruptedException {
        long wait = LAUNCH_GAP_MS - (System.currentTimeMillis() - lastLaunchMs);
        if (wait > 0) Thread.sleep(wait);
        lastLaunchMs = System.currentTimeMillis();
    }

    static String[] cmd(String... cmd) {
        if (!WINDOWS || cmd.length == 0 || !"jbang".equals(cmd[0])) return cmd;
        String[] out = cmd.clone();
        out[0] = "jbang.cmd";
        return out;
    }
}
