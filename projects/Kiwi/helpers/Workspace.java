// Shared helper — included via //SOURCES by Kiwi plugins that produce files in workspace/.
// No JBang header (not an entry point). Depends only on KernelEvent + PluginBase
// (provided by the including plugin's //SOURCES).
//
// Two responsibilities, so no plugin has to know another plugin's conventions:
//   1. ROOT / PROJECT_ROOT / MK8_ROOT — the one place that locates the Kiwi workspace, the Kiwi
//      project root (first ancestor with Start.java) and the MK8 repository root (kernel/Kernel.java).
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

    /** Kiwi project root — the first ancestor of the working directory that holds Start.java. */
    public static final Path PROJECT_ROOT = ancestorWith("Start.java", Path.of("").toAbsolutePath().normalize());

    /** Kiwi workspace: <project root>/workspace, or MK8_WORKSPACE_DIR (e.g. a test boot). */
    public static final Path ROOT = java.util.Optional.ofNullable(System.getenv("MK8_WORKSPACE_DIR")).filter(v -> !v.isBlank())
            .map(v -> Path.of(v).toAbsolutePath().normalize()).orElse(PROJECT_ROOT.resolve("workspace").normalize());

    /** MK8 repository root — the first ancestor that holds kernel/Kernel.java. */
    public static final Path MK8_ROOT = ancestorWith("kernel/Kernel.java", PROJECT_ROOT);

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

    private static Path ancestorWith(String marker, Path fallback) {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.exists(p.resolve(marker))) return p.normalize();
        return fallback;
    }
}
