// Shared file — included via //SOURCES by Kernel.java and helpers/BootHelper.java. No JBang header.

/**
 * Jbang — makes a {@code jbang ...} command line runnable by {@link ProcessBuilder} on every OS.
 *
 * On Windows the jbang launcher is {@code jbang.cmd}, which ProcessBuilder does not resolve
 * from a bare {@code jbang} (CreateProcess error=2). Any other command is returned unchanged.
 */
final class Jbang {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase().contains("win");

    private Jbang() {}

    static String[] cmd(String... cmd) {
        if (!WINDOWS || cmd.length == 0 || !"jbang".equals(cmd[0])) return cmd;
        String[] out = cmd.clone();
        out[0] = "jbang.cmd";
        return out;
    }
}
