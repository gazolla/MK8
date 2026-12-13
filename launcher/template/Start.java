///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../launcher/Boot.java

/**
 * Start — this application's own entry point: the platform's Boot for this folder.
 * The same as `jbang mk8 start __APP__` from anywhere inside MK8. Flags pass through
 * (e.g. --clean, --reset-memory, --no-onboard).
 *
 *   jbang projects/__APP__/Start.java          (from the MK8 root)
 *   jbang Start.java                         (from projects/__APP__/)
 */
public class Start {
    public static void main(String[] args) throws Exception {
        if (App.named(args) != null) { Boot.main(args); return; }
        String[] withApp = new String[args.length + 1];
        withApp[0] = "--app=__APP__";
        System.arraycopy(args, 0, withApp, 1, args.length);
        Boot.main(withApp);
    }
}
