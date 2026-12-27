///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES Boot.java
//SOURCES Dev.java
//SOURCES Stop.java
//SOURCES Health.java
//SOURCES InspectSchemas.java
//SOURCES TeamReport.java
//SOURCES Onboard.java
//SOURCES New.java

import java.nio.file.*;
import java.util.*;

/**
 * mk8 — the platform's command for its applications (folders under projects/ with agents/, system/
 * and tools/). The jbang-catalog.json at the MK8 root names it, so from anywhere inside MK8:
 *
 *   jbang mk8 apps                          the applications under projects/ (and the recipe each came from)
 *   jbang mk8 new <recipe>[@v] <name> [--recipe-file f] [--offline]   a new application from a recipe (mk8.tools)
 *   jbang mk8 recipes [search]                                      the recipes on mk8.tools
 *   jbang mk8 start  <app> [--clean] [--reset-memory] [--no-onboard]   with the interactive Console
 *   jbang mk8 dev    <app> [Dev flags]      headless; --prompt, --invoke, --assert-capability, --wait-ready
 *   jbang mk8 onboard <app> [--check]       first-run setup: LLM keys, variables, the plugins' setup steps
 *   jbang mk8 builder <app>                 MK8Builder: the application in a window (plugins, prompts, options, keys)
 *   jbang mk8 stop   [<app>]                the system on this MK8_SOCKET
 *   jbang mk8 health <app>                  environment, kernel, capabilities, workspace
 *   jbang mk8 report <app> [--since YYYY-MM-DD]   the team's indicators from the logs
 *   jbang mk8 inspect <app>                 every plugin.json: capabilities and events
 *   jbang mk8 version                       the platform's version (VERSION)
 *
 * Inside an application's folder the name can be left out.
 */
public class mk8 {

    static final String USAGE = """
            usage: jbang mk8 <command> [<app>] [flags]
              apps                         the applications under projects/ (and the recipe each came from)
              new <recipe>[@v] <name>      a new application from a recipe on mk8.tools (--recipe-file f, --offline, --no-onboard)
              recipes [search]             the recipes on mk8.tools
              start  <app> [flags]         start with the interactive Console (--clean, --reset-memory, --no-onboard)
              dev    <app> [flags]         headless (--prompt, --invoke, --assert-capability, --wait-ready, --clean)
              onboard <app> [--check]      first-run setup: LLM keys, variables, the plugins' setup steps
              builder <app>                the application in a window: plugins, prompts, options, keys
              stop   [<app>]               stop the system on this MK8_SOCKET
              health <app>                 environment, kernel, capabilities, workspace
              report <app> [--since D]     the team's indicators from the logs
              inspect <app>                every plugin.json: capabilities and events
              version                      the platform's version
            Inside an application's folder the name can be left out.""";

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) { System.out.println(USAGE); return; }
        Path root = App.mk8Root(Path.of(System.getProperty("user.dir")));
        if (root == null) { System.err.println("mk8: run inside the MK8 folder (no kernel/Kernel.java above here)"); System.exit(2); }

        String cmd = args[0];
        String[] rest = toAppFlag(Arrays.copyOfRange(args, 1, args.length));
        switch (cmd) {
            case "apps", "list" -> App.list(root).forEach(a -> System.out.println(App.describe(root, a)));
            case "new"     -> New.main(Arrays.copyOfRange(args, 1, args.length));
            case "recipes" -> New.recipes(Arrays.copyOfRange(args, 1, args.length));
            case "version" -> System.out.println(Files.isRegularFile(root.resolve("VERSION"))
                                    ? Files.readString(root.resolve("VERSION")).strip() : "0.0.0");
            case "start"   -> Boot.main(rest);
            case "onboard" -> Onboard.main(rest);
            case "builder" -> builder(root, rest);
            case "dev"     -> Dev.main(rest);
            case "stop"    -> Stop.main(rest);
            case "health"  -> Health.main(rest);
            case "report"  -> TeamReport.main(rest);
            case "inspect" -> InspectSchemas.main(rest);
            default -> { System.err.println("mk8: unknown command '" + cmd + "'\n" + USAGE); System.exit(2); }
        }
    }

    /** MK8Builder, in a process of its own: only it loads JavaFX. A wrong name is refused here, before that. */
    static void builder(Path root, String[] args) throws Exception {
        String app;
        try { app = App.dir(root, args).getFileName().toString(); }
        catch (IllegalArgumentException e) { System.err.println("mk8 builder: " + e.getMessage()); System.exit(2); return; }
        System.exit(new ProcessBuilder(Jbang.cmd("jbang", root.resolve("launcher/Builder.java").toString(), "--app=" + app))
                .directory(root.toFile()).inheritIO().start().waitFor());
    }

    /** A first argument that is not a flag names the application: it becomes --app=<name> (checked by App). */
    static String[] toAppFlag(String[] args) {
        if (args.length == 0 || args[0].startsWith("-") || App.named(args) != null) return args;
        String[] out = new String[args.length];
        out[0] = "--app=" + args[0];
        System.arraycopy(args, 1, out, 1, args.length - 1);
        return out;
    }
}
