// Shared file — included via //SOURCES in each project's Start.java. No JBang header.
//SOURCES ../kernel/Jbang.java
//SOURCES ../kernel/KernelSocket.java
//SOURCES ../kernel/ProcessTree.java
//SOURCES ../kernel/SafePath.java

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.*;

/**
 * BootHelper — Project root resolution (with GitHub fallback) and shared launcher primitives.
 *
 * Used by every Start.java runner and the platform launcher (launcher/Boot.java). Resolution order:
 *   1. Walk up from user.dir looking for kernel/Kernel.java  (local clone)
 *   2. Check ~/.jbang/mk8/ for a previously downloaded copy  (local cache)
 *   3. Download the repo zip from GitHub, extract to cache    (first remote run)
 *
 * The --update flag forces a fresh download even when the cache exists:
 *   jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/ChatAI/Start.java --update
 * It replaces the whole downloaded copy, so it refuses while an application there holds the
 * owner's data (.env, mind/, data/): that copy is for running the demos remotely, not for keeping
 * an application (those are built with jbang mk8 new inside a clone of MK8).
 */
class BootHelper {

    static final String REPO_ZIP   = "https://github.com/gazolla/MK8/archive/refs/heads/main.zip";
    static final String ZIP_PREFIX = "MK8-main/";
    static final Path   CACHE_DIR  =
            Path.of(System.getProperty("user.home"), ".jbang", "mk8");
    static final java.util.regex.Pattern ENV_KEY_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    static final int  MAX_ZIP_ENTRIES = 5000;
    static final long MAX_ZIP_BYTES   = 128L * 1024 * 1024;

    static Map<String, String> parseDotEnv(Path envFile) throws IOException {
        Map<String, String> parsed = new LinkedHashMap<>();
        for (String raw : Files.readAllLines(envFile, java.nio.charset.StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("export ")) line = line.substring(7).strip();
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).strip();
            if (!ENV_KEY_PATTERN.matcher(key).matches()) {
                System.err.println("[BOOT] WARNING: skipping invalid .env key '" + key + "' in " + envFile);
                continue;
            }
            String val = line.substring(eq + 1).strip();
            if (val.length() >= 2 && ((val.startsWith("\"") && val.endsWith("\""))
                    || (val.startsWith("'") && val.endsWith("'")))) {
                val = val.substring(1, val.length() - 1);
            }
            if (val.indexOf('\0') >= 0) continue;
            parsed.put(key, val);
        }
        return parsed;
    }

    /**
     * Sets keys in a .env file in place: a key already there keeps its line (its value replaced), a
     * new one goes at the end, a null or blank value removes it; comments and every other key are
     * kept. Written atomically and owner-only — for setup steps that save what they asked for.
     */
    static void updateDotEnv(Path envFile, Map<String, String> updates) throws IOException {
        for (String k : updates.keySet())
            if (!ENV_KEY_PATTERN.matcher(k).matches()) throw new IllegalArgumentException("not a variable name: " + k);
        List<String> lines = Files.isRegularFile(envFile)
                ? new ArrayList<>(Files.readAllLines(envFile, java.nio.charset.StandardCharsets.UTF_8)) : new ArrayList<>();
        Set<String> done = new HashSet<>();
        for (ListIterator<String> it = lines.listIterator(); it.hasNext(); ) {
            String t = it.next().strip();
            if (t.startsWith("export ")) t = t.substring(7).strip();
            int eq = t.indexOf('=');
            if (t.startsWith("#") || eq <= 0) continue;
            String k = t.substring(0, eq).strip();
            if (!updates.containsKey(k)) continue;
            String v = updates.get(k);
            if (v == null || v.isBlank() || !done.add(k)) it.remove();
            else it.set(k + "=" + dotEnvValue(v));
        }
        updates.forEach((k, v) -> { if (v != null && !v.isBlank() && !done.contains(k)) lines.add(k + "=" + dotEnvValue(v)); });
        Files.createDirectories(envFile.toAbsolutePath().getParent());
        Path tmp = envFile.resolveSibling(envFile.getFileName() + ".tmp");
        Files.writeString(tmp, String.join(System.lineSeparator(), lines) + System.lineSeparator(), java.nio.charset.StandardCharsets.UTF_8);
        try { Files.move(tmp, envFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException e) { Files.move(tmp, envFile, StandardCopyOption.REPLACE_EXISTING); }
        restrictToOwner(envFile);
    }

    /** A .env value: quoted when it holds a space, a tab, '#' or a quote (parseDotEnv reads it back). */
    static String dotEnvValue(String val) {
        boolean quote = val.contains(" ") || val.contains("\t") || val.contains("#") || val.contains("\"") || val.contains("'");
        return quote ? "\"" + val.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" : val;
    }

    /** Owner-only: POSIX 600, else an ACL with the owner alone (Windows). Best effort. */
    static void restrictToOwner(Path p) {
        try { Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")); return; }
        catch (UnsupportedOperationException ignored) {}
        catch (Exception e) { return; }
        try {
            var view = Files.getFileAttributeView(p, java.nio.file.attribute.AclFileAttributeView.class);
            if (view == null) return;
            view.setAcl(List.of(java.nio.file.attribute.AclEntry.newBuilder()
                    .setType(java.nio.file.attribute.AclEntryType.ALLOW).setPrincipal(view.getOwner())
                    .setPermissions(EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class)).build()));
        } catch (Exception ignored) {}
    }

    static Path safeCacheTarget(Path cacheDir, String name) throws IOException {
        if (name == null || name.isBlank() || name.startsWith("/") || name.startsWith("\\"))
            throw new SecurityException("Blocked absolute/blank zip entry: " + name);
        return SafePath.resolveWithin(cacheDir, name);
    }

    /**
     * Loads key=value pairs from {@code .env} files in the given directories (in order, so later
     * directories override earlier ones). Existing OS environment variables always take precedence;
     * when one differs from the file, Boot says so (key name only).
     */
    static Map<String, String> loadDotEnv(Path... dirs) {
        Map<String, String> vars = new LinkedHashMap<>();
        for (Path dir : dirs) {
            if (dir == null) continue;
            Path envFile = dir.resolve(".env");
            if (!Files.isRegularFile(envFile)) continue;
            try {
                for (var entry : parseDotEnv(envFile).entrySet()) {
                    String key = entry.getKey();
                    String val = entry.getValue();
                    String os = System.getenv(key);
                    if (os == null) vars.put(key, val);
                    else if (!os.equals(val))       // silent shadowing hides a wrong key or token — say so, never the values
                        System.out.println("[BOOT] WARNING: " + key + " is set in the environment and overrides "
                                + envFile + ". Remove it there (System Properties > Environment Variables, or"
                                + " Remove-Item Env:" + key + ") to use the file.");
                }
            } catch (IOException e) {
                System.err.println("[BOOT] WARNING: could not read " + envFile + ": " + e.getMessage());
            }
        }
        return Collections.unmodifiableMap(vars);
    }

    /**
     * Returns the resolved project root path.
     * Pass main()'s args so --update is honoured.
     */
    static Path findOrDownloadRoot(String[] args) throws Exception {
        boolean forceUpdate = false;
        for (String arg : args)
            if ("--update".equals(arg)) { forceUpdate = true; break; }

        // ── 1. Local clone ────────────────────────────────────────────────────
        Path cwd = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (Path p = cwd; p != null; p = p.getParent()) {
            if (Files.exists(p.resolve("kernel/Kernel.java")))
                return p;
        }

        // ── 2. Local cache ────────────────────────────────────────────────────
        if (!forceUpdate && Files.exists(CACHE_DIR.resolve("kernel/Kernel.java"))) {
            System.out.println("[BOOT] Using cached MK8 at: " + CACHE_DIR);
            System.out.println("[BOOT] Run with --update to refresh.\n");
            return CACHE_DIR;
        }

        // ── 3. Download from GitHub ───────────────────────────────────────────
        return download(forceUpdate);
    }

    private static Path download(boolean isUpdate) throws Exception {
        refuseToReplace(CACHE_DIR);
        System.out.println("[BOOT] " + (isUpdate ? "Updating" : "Downloading") + " MK8 from GitHub...");
        System.out.println("[BOOT] Source: " + REPO_ZIP);

        Path tmp = Files.createTempFile("mk8-", ".zip");
        try {
            // Download zip (with optional SHA-256 verification and size cap)
            try (InputStream in = URI.create(REPO_ZIP).toURL().openStream();
                 OutputStream fos = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                long downloaded = 0;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    downloaded += n;
                    if (downloaded > MAX_ZIP_BYTES) throw new IOException("Bootstrap zip exceeds byte limit");
                    fos.write(buf, 0, n);
                }
            }
            String expectedSha = System.getenv("MK8_BOOTSTRAP_SHA256");
            if (expectedSha != null && !expectedSha.isBlank()) {
                var md = java.security.MessageDigest.getInstance("SHA-256");
                byte[] hash = md.digest(Files.readAllBytes(tmp));
                StringBuilder hex = new StringBuilder();
                for (byte b : hash) hex.append(String.format("%02x", b));
                if (!hex.toString().equalsIgnoreCase(expectedSha.strip())) {
                    throw new SecurityException("Bootstrap zip SHA-256 mismatch");
                }
            }
            long sizeMb = Files.size(tmp) / 1024 / 1024;
            System.out.println("[BOOT] Download complete (" + sizeMb + " MB). Extracting...");

            // Wipe previous cache
            if (Files.exists(CACHE_DIR)) deleteTree(CACHE_DIR);
            Files.createDirectories(CACHE_DIR);

            // Extract — GitHub zips have a single root folder "MK8-main/"
            try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(tmp))) {
                ZipEntry entry;
                int entries = 0;
                long totalOut = 0;
                byte[] buf = new byte[8192];
                while ((entry = zis.getNextEntry()) != null) {
                    if (++entries > MAX_ZIP_ENTRIES) throw new SecurityException("Bootstrap zip exceeds entry limit");
                    String name = entry.getName();
                    if (!name.startsWith(ZIP_PREFIX)) { zis.closeEntry(); continue; }
                    name = name.substring(ZIP_PREFIX.length());
                    if (name.isBlank()) { zis.closeEntry(); continue; }

                    Path target = safeCacheTarget(CACHE_DIR, name);
                    if (entry.isDirectory()) {
                        Files.createDirectories(target);
                    } else {
                        Files.createDirectories(target.getParent());
                        try (OutputStream out = Files.newOutputStream(target)) {
                            int r;
                            while ((r = zis.read(buf)) >= 0) {
                                totalOut += r;
                                if (totalOut > MAX_ZIP_BYTES) throw new SecurityException("Bootstrap extraction exceeds byte limit");
                                out.write(buf, 0, r);
                            }
                        }
                    }
                    zis.closeEntry();
                }
            }

            System.out.println("[BOOT] Extracted to: " + CACHE_DIR + "\n");
            return CACHE_DIR;

        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * The applications under {@code copy}/projects that hold the owner's data: a .env, mind/, or a
     * data/ with something in it. Replacing the downloaded copy would delete them.
     */
    static List<String> ownerData(Path copy) throws IOException {
        List<String> found = new ArrayList<>();
        Path projects = copy.resolve("projects");
        if (!Files.isDirectory(projects)) return found;
        try (var apps = Files.list(projects)) {
            for (Path app : apps.filter(Files::isDirectory).sorted().toList()) {
                List<String> what = new ArrayList<>();
                if (Files.exists(app.resolve(".env"))) what.add(".env");
                if (Files.isDirectory(app.resolve("mind"))) what.add("mind/");
                Path data = app.resolve("data");
                if (Files.isDirectory(data)) try (var d = Files.list(data)) { if (d.findAny().isPresent()) what.add("data/"); }
                if (!what.isEmpty()) found.add(app.getFileName() + " (" + String.join(", ", what) + ")");
            }
        }
        return found;
    }

    /** Refuses to replace a downloaded copy that holds the owner's data (see {@link #ownerData}). */
    static void refuseToReplace(Path copy) throws IOException {
        if (!Files.isDirectory(copy)) return;
        List<String> kept = ownerData(copy);
        if (kept.isEmpty()) return;
        throw new IllegalStateException("[BOOT] ERROR: not replacing " + copy + ": it holds your data in "
                + String.join("; ", kept.stream().map(a -> "projects/" + a).toList())
                + ". Copy what you want to keep elsewhere (the mk8.tools installer migrates a Kiwi: "
                + "https://mk8.tools/install), then remove " + copy + " and run again.");
    }

    private static void deleteTree(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                Files.delete(f);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                Files.delete(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    // ── Shared launcher primitives ────────────────────────────────────────────

    static final long KERNEL_READY_MS = 30_000;

    /**
     * Partial isolation check. An instance on its own kernel socket must also keep every piece of
     * its state apart (all of {@code vars} set), and the default instance sets none of them: a
     * second instance that forgot one var silently writes into the first one's files (two writers,
     * no lock between them). Returns the vars still missing — empty when the set is all or none.
     */
    static List<String> missingIsolationVars(List<String> vars, Map<String, String> env, boolean ownSocket) {
        List<String> missing = new ArrayList<>();
        for (String v : vars) {
            String val = env.get(v);
            if (val == null || val.isBlank()) missing.add(v);
        }
        boolean none = missing.size() == vars.size();
        return (none && !ownSocket) || missing.isEmpty() ? List.of() : missing;
    }

    /** Tees System.out and System.err to {@code logFile} (overwritten on each boot). */
    static void setupLogging(File logFile) throws IOException {
        var original  = System.out;
        var logStream = new FileOutputStream(logFile, false);
        System.setOut(new PrintStream(new TeeOutputStream(original,  logStream), true));
        System.setErr(new PrintStream(new TeeOutputStream(System.err, logStream), true));
    }

    /** Waits until the Kernel accepts connections on {@code socket}, or throws on timeout. */
    static void waitForKernel(Path socket, long timeoutMs) throws Exception {
        System.out.print("[BOOT] Waiting for Kernel UDS socket...");
        if (!KernelSocket.awaitAlive(socket, timeoutMs))
            throw new RuntimeException("Kernel socket not ready — check logs/kernel.log");
        System.out.println(" Connected!\n");
    }

    /** Starts a background JBang/process command redirecting stdout+stderr to {@code logFile}. */
    static Process launchBackground(List<Process> bg, File dir, File logFile, String... cmd) throws Exception {
        Process p = new ProcessBuilder(Jbang.cmd(cmd))
                .directory(dir)
                .redirectOutput(ProcessBuilder.Redirect.to(logFile))
                .redirectErrorStream(true)
                .start();
        synchronized (bg) { bg.add(p); }
        return p;
    }

    /** Runs a foreground command streaming its combined output line-by-line to System.out. */
    static int streamForeground(File dir, String... cmd) throws Exception {
        Process p = new ProcessBuilder(Jbang.cmd(cmd))
                .directory(dir)
                .redirectErrorStream(true)
                .start();
        try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            reader.lines().forEach(System.out::println);
        }
        return p.waitFor();
    }

    /** Runs an interactive foreground process with inherited stdio and registers it in {@code bg}. */
    static int runInteractive(List<Process> bg, File dir, String... cmd) throws Exception {
        Process p = new ProcessBuilder(Jbang.cmd(cmd))
                .directory(dir)
                .inheritIO()
                .start();
        synchronized (bg) { bg.add(p); }
        return p.waitFor();
    }

    /** Prints the contents of {@code logFile} to System.out (lenient decode for OS codepages). */
    static void printLog(File logFile) {
        System.out.println("\n[BOOT] " + logFile.getName() + ":");
        System.out.println("──────────────────────────────────────────");
        try {
            String text = new String(Files.readAllBytes(logFile.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            System.out.print(text);
            if (!text.endsWith("\n")) System.out.println();
        }
        catch (IOException e) { System.err.println("[BOOT] Could not read log: " + e.getMessage()); }
        System.out.println("──────────────────────────────────────────");
    }

    /** Stops all tracked process trees (plugins before kernel) and removes {@code socket}. */
    static void cleanup(List<Process> bg, Path socket) {
        List<Process> snapshot;
        synchronized (bg) {
            if (bg.isEmpty()) return;
            snapshot = new ArrayList<>(bg);
            bg.clear();
        }
        System.out.println("\n[BOOT] Cleaning up...");
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            Process p = snapshot.get(i);
            if (p.isAlive()) {
                try {
                    long pid = p.pid();
                    ProcessTree.stop(p, 3000);
                    System.out.println("[BOOT] Terminated PID=" + pid);
                } catch (Exception ignored) {}
            }
        }
        try { Files.deleteIfExists(socket); } catch (Exception ignored) {}
        System.out.println("[BOOT] Shutdown complete.");
    }

    private static final class TeeOutputStream extends OutputStream {
        private final OutputStream a, b;
        TeeOutputStream(OutputStream a, OutputStream b) { this.a = a; this.b = b; }
        @Override public void write(int x) throws IOException { a.write(x); b.write(x); }
        @Override public void write(byte[] buf, int off, int len) throws IOException { a.write(buf, off, len); b.write(buf, off, len); }
        @Override public void flush() throws IOException { a.flush(); b.flush(); }
    }
}
