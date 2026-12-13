///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../../launcher/Boot.java

/**
 * Start — the Kiwi application's own entry point: the platform's Boot for this folder.
 * The same as `jbang mk8 start Kiwi` from anywhere inside MK8. Flags pass through
 * (e.g. --clean, --reset-memory, --update).
 *
 *   jbang projects/Kiwi/Start.java          (from the MK8 root)
 *   jbang Start.java                         (from projects/Kiwi/)
 */
public class Start {
    public static void main(String[] args) throws Exception {
        if (App.named(args) != null) { Boot.main(args); return; }
        String[] withApp = new String[args.length + 1];
        withApp[0] = "--app=Kiwi";
        System.arraycopy(args, 0, withApp, 1, args.length);
        Boot.main(withApp);
    }
}
