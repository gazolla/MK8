// Shared file (platform) — included via //SOURCES by the generator, the plugin installer and the registry tool. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    // ── what runs is what was published ───────────────────────────────────────
    //
    // A plugin's SHA-256 covers its files. These rules keep it covering what runs: a command or a
    // JBang directive that reaches outside the plugin's files at build or start (a URL, another
    // Maven repository, a version that moves) would run code nobody checked. The registry
    // (mk8.tools) applies the same rules when a plugin is published.

    /** A launch or setup command: jbang (or java), then a local .java file, before any option. */
    static String commandProblem(JsonNode cmd) {
        if (cmd == null || !cmd.isArray() || cmd.size() < 2) return "a command is [\"jbang\", \"File.java\", …]";
        String exe = cmd.get(0).asText(""), target = cmd.get(1).asText("");
        if (!exe.equals("jbang") && !exe.equals("java")) return "a command runs jbang (or java), not '" + exe + "'";
        if (!target.endsWith(".java") || target.startsWith("-"))
            return "a command runs a .java file, not '" + target + "'";
        for (JsonNode a : cmd) if (a.asText("").contains("://")) return "a command fetches nothing from the network: " + a.asText();
        return null;
    }

    private static final Pattern DIRECTIVE = Pattern.compile("(?m)^\\s*//(REPOS|DEPS|SOURCES|FILES|JAVAAGENT|JAVA_OPTIONS|RUNTIME_OPTIONS)\\b(.*)$");
    private static final Pattern MOVING_VERSION = Pattern.compile("(?i)LATEST|RELEASE|.*SNAPSHOT.*|.*[\\[\\](),+$].*");
    private static final Pattern GRAB = Pattern.compile("@(Grab|GrabResolver|Grapes)\\b");

    /** The JBang directives of one source file: Maven Central only, fixed versions, nothing from the network. */
    static String directiveProblem(String source) {
        Matcher g = GRAB.matcher(source);
        if (g.find()) return g.group() + " is not allowed: name dependencies with //DEPS, at a fixed version";
        Matcher m = DIRECTIVE.matcher(source);
        while (m.find()) {
            String d = m.group(1), v = m.group(2).strip();
            if (v.contains("://")) return "//" + d + " fetches from the network: " + v;
            switch (d) {
                case "REPOS", "JAVAAGENT" -> { return "//" + d + " is not allowed (dependencies come from Maven Central only)"; }
                case "DEPS" -> {
                    for (String gav : v.split("[\\s,]+")) {
                        if (gav.isEmpty()) continue;
                        String[] parts = gav.split("@", 2)[0].split(":");
                        if (parts.length < 3 || parts[2].isBlank() || MOVING_VERSION.matcher(parts[2]).matches())
                            return "//DEPS needs a fixed version: " + gav;
                    }
                }
                case "SOURCES", "FILES" -> { }                   // local files: the URL check above is the rule
                default -> { if (v.matches("(?i).*-(javaagent|agentpath|agentlib).*")) return "//" + d + " loads no Java agent: " + v; }
            }
        }
        return null;
    }

    /** What in a plugin's files breaks these rules (null when nothing does): its commands, its sources. */
    static String runProblem(JsonNode manifest, java.util.Map<String, String> sources) {
        String p = manifest.has("launch") ? commandProblem(manifest.path("launch").path("command")) : null;
        if (p == null && manifest.path("setup").isObject()) p = commandProblem(manifest.path("setup").path("command"));
        if (p != null) return "plugin.json: " + p;
        for (var e : sources.entrySet()) {
            String d = directiveProblem(e.getValue());
            if (d != null) return e.getKey() + ": " + d;
        }
        return null;
    }

    /** The source files under a plugin folder (.java, .jsh, .kt, .groovy), by relative path, with their text. */
    static java.util.Map<String, String> sources(Path dir) throws java.io.IOException {
        java.util.Map<String, String> m = new java.util.TreeMap<>();
        try (var w = Files.walk(dir)) {
            for (Path f : w.filter(Files::isRegularFile).filter(f -> f.toString().matches("(?i).*\\.(java|jsh|kt|groovy)$")).toList())
                m.put(dir.relativize(f).toString().replace('\\', '/'), Files.readString(f));
        }
        return m;
    }
}
