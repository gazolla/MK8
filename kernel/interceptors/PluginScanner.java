// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/**
 * PluginScanner — shared manifest discovery walker for kernel interceptors (DRY).
 *
 * Finds every plugin.json under a scan root while skipping the kernel's own directory,
 * dot/underscore directories (VCS, IDE, installer staging/backups), runtime state dirs
 * (workspace, data, logs, scratch), and any extra --scan-exclude names.
 */
final class PluginScanner {

    static final Set<String> DEFAULT_EXCLUDE = Set.of("workspace", "data", "logs", "scratch");

    private PluginScanner() {}

    static List<Path> findPluginFiles(Path scanRoot, Set<String> scanExclude) throws IOException {
        if (scanRoot == null || !Files.isDirectory(scanRoot)) return List.of();
        Set<String> extra = scanExclude != null ? scanExclude : Set.of();
        List<Path> found = new ArrayList<>();
        Path kernelDir = scanRoot.resolve("kernel");
        Files.walkFileTree(scanRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) {
                if (dir.equals(scanRoot)) return FileVisitResult.CONTINUE;
                String name = dir.getFileName().toString();
                boolean skip = dir.equals(kernelDir) || name.startsWith(".") || name.startsWith("_")
                        || DEFAULT_EXCLUDE.contains(name) || extra.contains(name);
                return skip ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                if ("plugin.json".equals(file.getFileName().toString())) found.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        found.sort(Comparator.naturalOrder());
        return found;
    }
}
