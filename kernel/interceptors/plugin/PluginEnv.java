// Shared file — included via //SOURCES in Kernel.java and launcher/Boot.java. No JBang header.
//FILES plugin-env.json

import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.nio.file.*;
import java.util.*;

/**
 * PluginEnv — the environment a plugin's process starts with. One rule for whoever starts it, the
 * boot or the kernel: a plugin gets only what it declares.
 *
 *   - the system's basic variables and the platform's own (the lists in plugin-env.json)
 *   - what its plugin.json declares: "envFrom", the house's "secrets", the key of each "llm" entry
 *   - what the installation grants: MK8_ENV_GRANT=plugin:NAME,other:NAME2 (*:NAME, every plugin)
 *
 * --inherit-env turns the rule off: every plugin gets everything.
 */
final class PluginEnv {

    static final String GRANT = "MK8_ENV_GRANT";
    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final JsonNode LISTS = lists();

    private PluginEnv() {}

    /** The variables of {@code all} the plugin in {@code pluginDir} gets. */
    static Map<String, String> of(Path pluginDir, Map<String, String> all, boolean inheritAll, String logsDir) {
        Map<String, String> out = new LinkedHashMap<>();
        if (inheritAll) out.putAll(all);
        else {
            JsonNode manifest = manifest(pluginDir);
            Set<String> basic = WINDOWS ? new TreeSet<>(String.CASE_INSENSITIVE_ORDER) : new HashSet<>();   // Path, windir
            LISTS.path("basic").forEach(n -> basic.add(n.asText()));
            Set<String> given = new HashSet<>(declared(manifest));
            LISTS.path("platform").forEach(n -> given.add(n.asText()));
            given.addAll(granted(manifest.path("id").asText(""), all.get(GRANT)));
            all.forEach((k, v) -> { if (basic.contains(k) || given.contains(k)) out.put(k, v); });
        }
        if (logsDir != null) out.put("MK8_LOGS_DIR", logsDir);
        return out;
    }

    /** The names a plugin.json declares. */
    static Set<String> declared(JsonNode manifest) {
        Set<String> out = new LinkedHashSet<>();
        manifest.path("envFrom").forEach(v -> out.add(v.asText("")));
        manifest.path("secrets").forEach(s -> { if (PluginConfig.houseSecret(s)) out.add(s.path("key").asText()); });
        JsonNode llm = manifest.path("llm");
        String key = llmKeyEnv(llm);
        if (!key.isBlank()) out.add(key);
        else if ("agent".equals(manifest.path("type").asText())) out.add(new PluginConfig(manifest).llmApiKeyEnv());
        llm.path("fallbacks").forEach(fb -> out.add(llmKeyEnv(fb)));
        out.remove("");
        return out;
    }

    /**
     * The key variable an llm entry reads: its explicit {@code apiKeyEnv}, else its {@code provider}'s
     * ({@code <PROVIDER>_API_KEY}, the convention of every provider agent/LlmEndpoints knows); "" if neither.
     */
    static String llmKeyEnv(JsonNode entry) {
        String k = entry.path("apiKeyEnv").asText("");
        if (!k.isBlank()) return k;
        String p = entry.path("provider").asText("");
        return p.isBlank() ? "" : p.toUpperCase(Locale.ROOT) + "_API_KEY";
    }

    /** The names a grant ("plugin:NAME,*:NAME2") gives to one plugin. */
    static Set<String> granted(String id, String grant) {
        Set<String> out = new HashSet<>();
        for (String g : grant == null ? new String[0] : grant.split("[,;\\s]+")) {
            int c = g.indexOf(':');
            if (c > 0 && c < g.length() - 1 && (g.startsWith("*:") || g.substring(0, c).equals(id))) out.add(g.substring(c + 1));
        }
        return out;
    }

    /**
     * The variables that exist, were not given and are named in the plugin's own code: most likely
     * one its plugin.json forgot. Only NAMES_LIKE_THIS: a shell also sets "_" or "ERROR", which code
     * quotes for other reasons. Told in the log by whoever starts it, never the values.
     */
    static List<String> missing(Path pluginDir, Map<String, String> all, Map<String, String> given) {
        Set<String> out = new TreeSet<>();
        try (var files = Files.list(pluginDir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String code = Files.readString(f);
                for (String k : all.keySet()) if (!given.containsKey(k) && k.matches("[A-Z0-9]+(_[A-Z0-9]+)+") && code.contains("\"" + k + "\"")) out.add(k);
            }
        } catch (Exception e) { System.err.println("[ENV] cannot read the code in " + pluginDir + ": " + e.getMessage()); }
        return List.copyOf(out);
    }

    /** The log line for {@link #missing}, or null when nothing is. */
    static String warning(Path pluginDir, Map<String, String> all, Map<String, String> given) {
        List<String> names = missing(pluginDir, all, given);
        return names.isEmpty() ? null : "[ENV] WARNING: " + pluginDir.getFileName() + " names " + String.join(", ", names)
                + " but its plugin.json does not declare it: not given. Declare it in \"envFrom\" (or \"secrets\"), or grant it with "
                + GRANT + "=<plugin id>:<NAME>.";
    }

    private static JsonNode manifest(Path pluginDir) {
        try { return KernelEvent.MAPPER.readTree(pluginDir.resolve("plugin.json").toFile()); }
        catch (Exception e) {
            System.err.println("[ENV] WARNING: cannot read " + pluginDir + "/plugin.json, only the common variables are given: " + e.getMessage());
            return KernelEvent.MAPPER.createObjectNode();
        }
    }

    private static JsonNode lists() {
        try (InputStream in = PluginEnv.class.getResourceAsStream("/plugin-env.json")) {
            return KernelEvent.MAPPER.readTree(Objects.requireNonNull(in, "plugin-env.json is not in the build"));
        } catch (Exception e) { throw new IllegalStateException("cannot read plugin-env.json", e); }
    }
}
