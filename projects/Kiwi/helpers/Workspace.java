// Shared helper — included via //SOURCES by Kiwi plugins that produce files in workspace/.
// No JBang header (not an entry point). Depends only on KernelEvent + PluginBase
// (provided by the including plugin's //SOURCES).
//
// Two responsibilities, so no plugin has to know another plugin's conventions:
//   1. ROOT — the one place that locates the Kiwi workspace directory.
//   2. announce(...) — publishes "workspace.file.updated" after a file was written, so
//      interfaces (Telegram, …) learn about it from the bus instead of watching the folder.
//
// Event contract:
//   type      workspace.file.updated
//   payload   {"path": "<absolute path>", "name": "<file name>"}
//   sessionId the session of the request that produced the file (may be null)

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class Workspace {

    public static final String EVT_FILE_UPDATED = "workspace.file.updated";

    /** Kiwi workspace: <project root>/workspace, the project root being the first ancestor with Start.java. */
    public static final Path ROOT = find();

    private Workspace() {}

    /** Announces a produced/updated workspace file on behalf of the request {@code origin}. */
    public static void announce(Path file, KernelEvent origin, String source, OutputStream out) {
        try {
            Path abs = file.toAbsolutePath().normalize();
            String payload = KernelEvent.MAPPER.writeValueAsString(Map.of(
                    "path", abs.toString(), "name", abs.getFileName().toString()));
            PluginBase.publish(KernelEvent.withSession(EVT_FILE_UPDATED, payload, source,
                    origin != null ? origin.sessionId() : null), out);
        } catch (Exception e) {
            System.err.println("[WORKSPACE] announce failed for " + file + ": " + e.getMessage());
        }
    }

    private static Path find() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.exists(p.resolve("Start.java"))) return p.resolve("workspace").normalize();
        return Path.of("workspace").toAbsolutePath().normalize();
    }
}
