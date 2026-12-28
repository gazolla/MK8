///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/KernelEvent.java
//SOURCES Onboard.java
//SOURCES DevClient.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.File;
import java.nio.file.*;
import java.util.*;

/**
 * Health — shows the status of a running MK8 application.
 *
 * Checks:
 *   1. The keys its plugins need (from their manifests): where each is — OS env, .env, or the vault
 *   2. Kernel socket (alive / not found, via a transient DevClient connection)
 *   3. Registered capabilities — queried LIVE from the kernel via the built-in
 *      `system.capability.list` capability (MK8), instead of MK7's CapReg.log
 *   4. workspace/ contents
 *
 * Usage: jbang mk8 health <app> (or launcher/Health.java --app <app>, or from inside the application).
 * Exits with 1 when no kernel answers, so a script can tell.
 */
public class Health {

    static final Path SOCKET = Path.of(KernelEvent.DEFAULT_SOCKET);
    static final String CLIENT_ID = "health-check";

    // ANSI colours
    static final String G = "[32m", R = "[31m",
                        Y = "[33m", B = "[1m", X = "[0m";

    public static void main(String[] args) throws Exception {
        Path root = projectRoot(args);
        System.out.println(B + "── " + root.getFileName() + " Health ────────────────────────────────" + X);

        showKeys(root);
        System.out.println();

        boolean kernelUp = checkKernel(root);
        System.out.println();

        if (kernelUp) {
            showRegistered(root);
            System.out.println();
        }

        showWorkspace(root);
        System.out.println(B + "────────────────────────────────────────────────" + X);
        if (!kernelUp) System.exit(1);
    }

    // ── Environment ───────────────────────────────────────────────────────────

    /** The keys the application's plugins need (Onboard.keys): where each is, never its value. */
    static void showKeys(Path app) throws Exception {
        System.out.println(B + "Keys" + X);
        Map<String, String> dotEnv = BootHelper.loadDotEnv(App.mk8Root(app), app);
        for (var k : Onboard.keys(app, dotEnv)) {
            String who = String.join(", ", k.plugins());
            if (k.source() != null)
                System.out.printf("  " + G + "✓" + X + "  %-28s %s  (%s)%n", k.key(), k.source(), who);
            else if (k.llm())
                System.out.printf("  " + R + "✗" + X + "  %-28s NOT SET — the LLM of %s; set it in .env%n", k.key(), who);
            else if (k.personal())
                System.out.printf("  " + X + "-" + X + "  %-28s each person's own, in the vault (asked in the chat)  (%s)%n", k.key(), who);
            else
                System.out.printf("  " + X + "-" + X + "  %-28s not in the environment: the vault's (asked in the chat when first needed)  (%s)%n", k.key(), who);
        }
    }

    // ── Kernel ────────────────────────────────────────────────────────────────

    static boolean checkKernel(Path root) {
        if (!KernelSocket.isAlive(SOCKET)) {
            System.out.println(R + "✗ Kernel" + X + "  socket not found — run: jbang mk8 start " + root.getFileName());
            return false;
        }
        try (DevClient c = DevClient.connect(CLIENT_ID, List.of())) {
            System.out.println(G + "✓ Kernel" + X + "  up  →  " + SOCKET);
            return true;
        } catch (Exception e) {
            System.out.println(R + "✗ Kernel" + X + "  socket exists but refused connection");
            return false;
        }
    }

    // ── Registered capabilities (live query) ──────────────────────────────────

    static void showRegistered(Path root) {
        List<JsonNode> caps = queryLiveCapabilities();
        if (caps == null) {
            System.out.println(Y + "? Capabilities" + X + "  could not query the kernel");
            return;
        }
        if (caps.isEmpty()) {
            System.out.println(Y + "? Capabilities" + X + "  none registered yet");
            return;
        }

        var live = caps.stream().filter(c -> c.path("live").asBoolean(false)).toList();
        var offline = caps.stream().filter(c -> !c.path("live").asBoolean(false)).toList();

        System.out.println(B + "Capabilities  (" + live.size() + " live, " + offline.size() + " on-demand/offline)" + X);
        if (!live.isEmpty()) {
            System.out.println("  Live:");
            live.forEach(c -> System.out.printf("    " + G + "✓" + X + "  %-35s → %s%n",
                    c.path("capability").asText(), c.path("provider").asText()));
        }
        if (!offline.isEmpty()) {
            System.out.println("  On-demand / offline:");
            offline.forEach(c -> System.out.printf("    " + Y + "·" + X + "  %-35s → %s%n",
                    c.path("capability").asText(), c.path("provider").asText()));
        }
    }

    /** Invokes the kernel built-in `system.capability.list` and returns the catalog entries. */
    static List<JsonNode> queryLiveCapabilities() {
        String corrId = UUID.randomUUID().toString();
        String payload = "";
        try {
            payload = KernelEvent.MAPPER.writeValueAsString(Map.of("name", "system.capability.list"));
            try (DevClient c = DevClient.connect(CLIENT_ID, List.of("capability.result", "capability.error"))) {
                KernelEvent req = KernelEvent.withCorrelation("capability.invoke", payload, CLIENT_ID, corrId, null);
                KernelEvent ev = c.request(req, 5000L,
                        e -> corrId.equals(e.correlationId())
                             && ("capability.result".equals(e.type()) || "capability.error".equals(e.type())));
                if (ev == null || "capability.error".equals(ev.type())) return null;
                JsonNode r = KernelEvent.MAPPER.readTree(ev.payload());
                JsonNode arr = r.has("result") ? KernelEvent.MAPPER.readTree(r.get("result").asText()) : r;
                List<JsonNode> out = new ArrayList<>();
                if (arr.isArray()) arr.forEach(out::add);
                return out;
            }
        } catch (Exception e) {
            return null;
        }
    }

    // ── Workspace ─────────────────────────────────────────────────────────────

    static void showWorkspace(Path root) {
        File ws = root.resolve("workspace").toFile();
        if (!ws.exists()) {
            System.out.println(Y + "? workspace/" + X + "  directory not found");
            return;
        }
        File[] files = ws.listFiles(f -> !f.getName().startsWith("."));
        if (files == null || files.length == 0) {
            System.out.println("workspace/  (empty)");
            return;
        }
        System.out.println(B + "workspace/  (" + files.length + " file(s))" + X);
        Arrays.stream(files)
                .sorted(Comparator.comparingLong(File::lastModified).reversed())
                .forEach(f -> System.out.printf("  %-42s  %,6d bytes%n", f.getName(), f.length()));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** The application's folder: --app, or the one the current directory is in (see App). */
    static Path projectRoot(String[] args) {
        Path root = App.mk8Root(Path.of(System.getProperty("user.dir")));
        if (root == null) throw new IllegalStateException("run inside the MK8 folder (no kernel/Kernel.java above " + System.getProperty("user.dir") + ")");
        return App.dir(root, args);
    }
}
