// Shared helper — included via //SOURCES by Kiwi plugins that produce files in workspace/.
// No JBang header (not an entry point). Depends only on KernelEvent + PluginBase
// (provided by the including plugin's //SOURCES).
//
// Two responsibilities, so no plugin has to know another plugin's conventions:
//   1. ROOT / PROJECT_ROOT / MK8_ROOT — the one place that locates the Kiwi workspace, the Kiwi
//      project root (first ancestor with Start.java) and the MK8 repository root (kernel/Kernel.java).
//   2. announce(...) — publishes "workspace.file.updated" after a file was written, so
//      interfaces (Telegram, …) learn about it from the bus instead of watching the folder.
//   3. Safe writes (docs/concorrencia.md C1/C2): writeAtomic/copyAtomic (temp file + rename, so a
//      reader never sees half a file), version (short content hash, the same as the context's
//      saves) and lockOf (one lock per file, for check-and-write and appends). A lock inside the
//      process is enough because the kernel runs one process per plugin.
//
// Event contract:
//   type      workspace.file.updated
//   payload   {"path": "<absolute path>", "name": "<file name>"}
//   sessionId the session of the request that produced the file (may be null)

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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

    // ── Safe writes ─────────────────────────────────────────────────────────────

    /** The version of a file that does not exist yet. */
    public static final String NEW_VERSION = "new";

    private static final Map<Path, Object> LOCKS = new ConcurrentHashMap<>();

    /** One lock per file (by absolute path): hold it to compare a version and write as one step. */
    public static Object lockOf(Path f) {
        return LOCKS.computeIfAbsent(f.toAbsolutePath().normalize(), k -> new Object());
    }

    /** Short content hash of a file; {@link #NEW_VERSION} when it does not exist. */
    public static String version(Path f) throws IOException {
        if (!Files.exists(f)) return NEW_VERSION;
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f));
            return java.util.HexFormat.of().formatHex(h, 0, 6);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Writes via a unique temp file next to {@code f} + atomic rename: a reader never sees half a file. */
    public static void writeAtomic(Path f, String text) throws IOException {
        Files.createDirectories(f.toAbsolutePath().getParent());
        Path tmp = Files.createTempFile(f.toAbsolutePath().getParent(), "." + f.getFileName(), ".tmp");
        try {
            Files.writeString(tmp, text);
            moveIntoPlace(tmp, f);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Copies {@code from} over {@code to} the same way (temp file next to the target + atomic rename). */
    public static void copyAtomic(Path from, Path to) throws IOException {
        Files.createDirectories(to.toAbsolutePath().getParent());
        Path tmp = Files.createTempFile(to.toAbsolutePath().getParent(), "." + to.getFileName(), ".tmp");
        try {
            Files.copy(from, tmp, StandardCopyOption.REPLACE_EXISTING);
            moveIntoPlace(tmp, to);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Tries of the rename while a reader holds the target open (Windows refuses it meanwhile). */
    static final int MOVE_TRIES = 40;

    /**
     * Renames the temp file over {@code f}. On Windows a file another thread or process is reading
     * cannot be replaced (AccessDenied) — a read takes milliseconds, so the rename is tried again
     * for up to ~2 s before giving up. The target is never left half written either way.
     */
    private static void moveIntoPlace(Path tmp, Path f) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                try {
                    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (java.nio.file.AccessDeniedException e) {
                if (attempt >= MOVE_TRIES) throw e;
                try { Thread.sleep(Math.min(5L * attempt, 100)); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw e; }
            }
        }
    }

    private static Path ancestorWith(String marker, Path fallback) {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.exists(p.resolve(marker))) return p.normalize();
        return fallback;
    }
}
