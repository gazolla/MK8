// Shared file — included via //SOURCES by the platform's generator and its tests. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Recipe — what an MK8 application is made of, as data: the generator (jbang mk8 new <recipe> <name>)
 * reads it and builds projects/<name>. A recipe is declarative JSON and never code: the worst a
 * recipe can do is ask for plugins, and every plugin is checked by mk8.tools and by the installer.
 *
 * <pre>
 * { "recipe": "kiwi", "version": "1.0.0", "description": "…", "platform": ">=1.0.0",
 *   "plugins": ["vault@1.0.0", "assistant@1.2.0", …], "frontDoor": "assistant" }
 * </pre>
 *
 * The folder of each plugin (agents/, system/, tools/) comes from its type, its dependencies from
 * its requires, the secrets and keys to ask for from its plugin.json (Onboard) — none of that is in
 * the recipe. Any other field is refused, so nothing (a script, a URL, a secret) rides along unseen.
 */
final class Recipe {

    private Recipe() {}

    static final Pattern NAME    = Pattern.compile("^[a-z0-9][a-z0-9-]{1,48}$");
    static final Pattern VERSION = Pattern.compile("^\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?$");
    static final Pattern MINIMUM = Pattern.compile("^(>=)?\\s*\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?$");
    static final Set<String> FIELDS = Set.of("recipe", "version", "description", "platform", "plugins", "frontDoor");
    static final int DESCRIPTION_MAX = 500;

    /** Every problem with a recipe, in plain words; empty when it is valid. */
    static List<String> problems(JsonNode r) {
        List<String> p = new ArrayList<>();
        if (r == null || !r.isObject()) return List.of("a recipe is a JSON object");
        r.fieldNames().forEachRemaining(f -> { if (!FIELDS.contains(f)) p.add("unknown field '" + f + "' (a recipe holds only " + String.join(", ", FIELDS.stream().sorted().toList()) + ")"); });
        String id = r.path("recipe").asText("");
        if (!NAME.matcher(id).matches()) p.add("recipe must be a name like 'kiwi' (lowercase letters, digits and '-')");
        if (!VERSION.matcher(r.path("version").asText("")).matches()) p.add("version must be like 1.0.0");
        String d = r.path("description").asText("").strip();
        if (d.isEmpty()) p.add("description is required: what this application is for");
        else if (d.length() > DESCRIPTION_MAX) p.add("description is longer than " + DESCRIPTION_MAX + " characters");
        if (r.has("platform") && !MINIMUM.matcher(r.path("platform").asText("")).matches())
            p.add("platform must be a minimum version, e.g. \">=1.0.0\"");
        Map<String, String> plugins = plugins(r, p);
        if (r.has("frontDoor")) {
            String door = r.path("frontDoor").asText("");
            if (!plugins.containsKey(door)) p.add("frontDoor '" + door + "' is not one of the recipe's plugins");
        }
        return p;
    }

    /** The recipe's plugins, id → version, in order; problems go to {@code p}. */
    static Map<String, String> plugins(JsonNode r, List<String> p) {
        Map<String, String> out = new LinkedHashMap<>();
        JsonNode list = r.path("plugins");
        if (!list.isArray() || list.isEmpty()) { p.add("plugins must list at least one \"id@version\""); return out; }
        Set<String> seen = new HashSet<>();
        for (JsonNode n : list) {
            String s = n.asText("");
            int at = s.lastIndexOf('@');
            String id = at < 0 ? s : s.substring(0, at), v = at < 0 ? "" : s.substring(at + 1);
            if (!n.isTextual() || !NAME.matcher(id).matches() || !VERSION.matcher(v).matches()) {
                p.add("'" + s + "' is not \"id@version\" (e.g. \"vault@1.0.0\")");
                continue;
            }
            if (!seen.add(id)) p.add(id + " is listed twice");
            out.put(id, v);
        }
        return out;
    }

    /** A name for a new application under projects/: the same rule as a plugin id. */
    static boolean validName(String name) { return name != null && NAME.matcher(name).matches(); }
}
