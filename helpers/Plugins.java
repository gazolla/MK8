// Shared file (platform) — included via //SOURCES by the generator, the plugin installer and the registry tool. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Plugins — the plugins installed in an MK8 application, read from their folders: tools/, system/
 * and agents/, one plugin per folder with its plugin.json (folders starting with "_" are staging,
 * backups or removals in progress and do not count). The folders are the only record of what is
 * installed: id and version come from each plugin.json.
 */
final class Plugins {

    private Plugins() {}

    static final List<String> KINDS = List.of("tools", "system", "agents");

    /** One installed plugin. {@code core}: part of the application, never removed. */
    record Local(String id, String type, String version, boolean core, Path dir, JsonNode manifest) {}

    /** Every installed plugin under {@code appRoot}, by id. */
    static List<Local> installed(Path appRoot) {
        List<Local> all = new ArrayList<>();
        for (String kind : KINDS) {
            Path base = appRoot.resolve(kind);
            if (!Files.isDirectory(base)) continue;
            try (var dirs = Files.list(base)) {
                for (Path d : dirs.filter(Files::isDirectory).filter(d -> !d.getFileName().toString().startsWith("_")).toList()) {
                    Path pj = d.resolve("plugin.json");
                    if (!Files.isRegularFile(pj)) continue;
                    try {
                        JsonNode m = KernelEvent.MAPPER.readTree(pj.toFile());
                        String id = m.path("id").asText("");
                        if (!id.isBlank()) all.add(new Local(id, m.path("type").asText(""), m.path("version").asText("0.0.0"),
                                m.path("core").asBoolean(false), d, m));
                    } catch (Exception ignored) { }      // a broken plugin.json is not an installed plugin
                }
            } catch (Exception ignored) { }
        }
        all.sort(Comparator.comparing(Local::id));
        return all;
    }

    /** The installed plugin with this id, or null. */
    static Local find(Path appRoot, String id) {
        return installed(appRoot).stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
    }

    /**
     * SemVer order: numbers compared one by one; a pre-release (1.0.0-beta.1) comes before its
     * release (1.0.0); build metadata (+…) is ignored. Unparseable parts count as 0.
     */
    static int compareVersions(String a, String b) {
        String[] x = a.split("\\+", 2)[0].split("-", 2), y = b.split("\\+", 2)[0].split("-", 2);
        String[] xn = x[0].split("\\."), yn = y[0].split("\\.");
        for (int i = 0; i < Math.max(xn.length, yn.length); i++) {
            int c = Long.compare(num(xn, i), num(yn, i));
            if (c != 0) return c;
        }
        if (x.length != y.length) return x.length == 1 ? 1 : -1;     // a release outranks its pre-release
        if (x.length == 1) return 0;
        String[] xp = x[1].split("\\."), yp = y[1].split("\\.");
        for (int i = 0; i < Math.min(xp.length, yp.length); i++) {
            boolean xd = xp[i].matches("\\d+"), yd = yp[i].matches("\\d+");
            int c = xd && yd ? Long.compare(Long.parseLong(xp[i]), Long.parseLong(yp[i]))
                  : xd ? -1 : yd ? 1 : xp[i].compareTo(yp[i]);
            if (c != 0) return Integer.signum(c);
        }
        return Integer.compare(xp.length, yp.length);
    }

    /**
     * The platform's version: the first line of {@code <MK8 root>/VERSION}. "0.0.0" when the file is
     * missing (a platform from before versioning) — any requires.platform then fails, as it should.
     */
    static String platformVersion(Path mk8Root) {
        try {
            String v = Files.readAllLines(mk8Root.resolve("VERSION")).stream().map(String::strip)
                    .filter(l -> !l.isEmpty()).findFirst().orElse("");
            return v.matches("\\d+(\\.\\d+)*([-+].*)?") ? v : "0.0.0";
        } catch (Exception e) { return "0.0.0"; }
    }

    /**
     * What a plugin's {@code requires.platform} asks that this platform does not meet, or null.
     * The requirement is a minimum: "1.2.0" or ">=1.2.0" (nothing else, so a typo is refused, not ignored).
     */
    static String platformGap(JsonNode requires, String have) {
        String want = requires == null ? "" : requires.path("platform").asText("").strip();
        if (want.isEmpty()) return null;
        String min = want.startsWith(">=") ? want.substring(2).strip() : want;
        if (!min.matches("\\d+(\\.\\d+)*(-[0-9A-Za-z.-]+)?"))
            return "an unreadable platform requirement '" + want + "' (write a minimum version, e.g. \">=1.0.0\")";
        return compareVersions(have, min) >= 0 ? null
                : "the MK8 platform " + min + " or newer (this computer has " + have + "; update MK8 first)";
    }

    private static long num(String[] parts, int i) {
        try { return i < parts.length ? Long.parseLong(parts[i]) : 0; } catch (NumberFormatException e) { return 0; }
    }
}
