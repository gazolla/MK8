import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shared path-containment, safe-identifier, and terminal-sanitization utilities (DRY across kernel, helpers, and tools).
 */
final class SafePath {

    static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]*$");

    private SafePath() {}

    static String requireSafeId(String id) {
        if (id == null || id.isBlank() || ".".equals(id) || "..".equals(id) || id.contains("..")
                || !SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid identifier: " + id);
        }
        return id;
    }

    static boolean isSafeId(String id, Pattern pattern) {
        if (id == null || id.isBlank() || ".".equals(id) || "..".equals(id) || id.contains("..")) return false;
        return (pattern != null ? pattern : SAFE_ID).matcher(id).matches();
    }

    /**
     * Resolves {@code untrusted} strictly inside {@code root}, verifying canonical ancestry with
     * {@code toRealPath()} so symlinks/junctions (including on non-existent target leaf paths) cannot escape.
     */
    static Path resolveWithin(Path root, String untrusted) throws IOException {
        if (untrusted == null || untrusted.indexOf('\0') >= 0) {
            throw new SecurityException("Invalid path");
        }
        Path base = toRealOrNormalized(root);
        Path candidate = base.resolve(untrusted).normalize();
        if (!candidate.startsWith(base)) {
            throw new SecurityException("Path traversal blocked: " + untrusted);
        }
        Path real = toRealOrNormalized(candidate);
        if (!real.startsWith(base)) {
            throw new SecurityException("Symlink traversal blocked: " + untrusted);
        }
        return real;
    }

    /** Resolves existing canonical path or canonicalizes the deepest existing ancestor. */
    static Path toRealOrNormalized(Path p) throws IOException {
        Path abs = p.toAbsolutePath().normalize();
        if (Files.exists(abs)) {
            return abs.toRealPath();
        }
        List<Path> tail = new ArrayList<>();
        Path cur = abs;
        while (cur != null && !Files.exists(cur)) {
            if (cur.getFileName() != null) tail.add(cur.getFileName());
            cur = cur.getParent();
        }
        Path resolved = (cur != null && Files.exists(cur)) ? cur.toRealPath() : abs;
        for (int i = tail.size() - 1; i >= 0; i--) {
            resolved = resolved.resolve(tail.get(i));
        }
        return resolved.normalize();
    }

    /** Case-insensitive segment check against reserved directory/file names. */
    static boolean hasReservedSegment(Path rel, Set<String> lowerNames) {
        if (rel == null || lowerNames == null || lowerNames.isEmpty()) return false;
        for (int i = 0; i < rel.getNameCount(); i++) {
            String seg = rel.getName(i).toString().toLowerCase(Locale.ROOT);
            if (lowerNames.contains(seg)) return true;
        }
        return false;
    }

    /** Strips C0 control characters (including ESC/BEL) from untrusted single-line or terminal text. */
    static String stripControlChars(String s, boolean allowNewlines) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n') {
                if (allowNewlines) sb.append(c);
                continue;
            }
            if (c == '\t') {
                if (allowNewlines) sb.append(c); else sb.append(' ');
                continue;
            }
            if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F)) continue;
            sb.append(c);
        }
        return sb.toString();
    }
}
