// Shared file — included via //SOURCES in each plugin (no JBang header).

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * PluginConfig — Typed, lazy-accessor wrapper around a plugin's plugin.json manifest.
 *
 * Wraps the raw Jackson JsonNode tree representing the plugin configuration.
 * By avoiding static POJO bindings, it remains lightweight and compatible with
 * JBang single-file compilation while providing structured accessors for all fields.
 * Accessors are organized into section-specific groups covering root identity,
 * capability declarations, wildcard subscriptions, and launch commands.
 *
 * Provides typed getters with safe defaults for LLM configurations (model, baseUrl,
 * apiKeyEnv) and agent execution limits (max rounds, tool calls, tool tags). Safe fallback values ensure that
 * missing json fields never throw Exceptions, making it extremely robust.
 * Loader method automatically handles reading from disk and parsing into records.
 */
record PluginConfig(JsonNode raw) {

    /**
     * A key a plugin declares in "secrets" that may live in .env instead of the vault (the setup
     * counts it there), so it reaches the plugin by that exact name: the house's one — no
     * "account", or one that includes "casa". A person's own ("pessoal" only) is the vault's, never
     * the environment's (that would be the owner's, used in her conversation); nor is a family by
     * prefix (WEB_LOGIN_*).
     */
    static boolean houseSecret(JsonNode sec) {
        String k = sec.path("key").asText("");
        if (k.isBlank() || k.contains("*")) return false;
        JsonNode acc = sec.path("account");
        if (!acc.isArray() || acc.isEmpty()) return true;
        for (JsonNode a : acc) if ("casa".equals(a.asText())) return true;
        return false;
    }

    // root
    public String id()          { return raw.path("id").asText(""); }
    public String type()        { return raw.path("type").asText(""); }
    public String version()     { return raw.path("version").asText(""); }
    public String description() { return raw.path("description").asText(""); }

    // lifecycle
    public String  lifecycleMode()      { return raw.path("lifecycle").path("mode").asText("persistent"); }
    public int     idleTimeoutSeconds() { return raw.path("lifecycle").path("idleTimeoutSeconds").asInt(300); }
    public boolean onDemand()           { return "on-demand".equals(lifecycleMode()); }
    public boolean persistent()         { return "persistent".equals(lifecycleMode()); }

    // llm
    public String llmModel()       { return raw.path("llm").path("model").asText("meta/llama-3.3-70b-instruct"); }
    public String llmBaseUrl()     { return raw.path("llm").path("baseUrl").asText("https://integrate.api.nvidia.com/v1"); }
    public String llmApiKeyEnv()   { return raw.path("llm").path("apiKeyEnv").asText("NVIDIA_API_KEY"); }
    public int    llmMaxTokens()   { return raw.path("llm").path("maxTokens").asInt(4096); }
    public double llmTemperature() { return raw.path("llm").path("temperature").asDouble(0.2); }

    // agent
    public int     agentMaxRounds()                 { return raw.path("agent").path("maxRounds").asInt(5); }
    public int     agentMaxDelegations()            { return raw.path("agent").path("maxDelegations").asInt(3); }
    public int     agentMaxToolCalls()              { return raw.path("agent").path("maxToolCalls").asInt(20); }
    public int     agentMaxConcurrent()             { return raw.path("agent").path("maxConcurrentMissions").asInt(1); }
    public boolean agentSeeInternalTools()          { return raw.path("agent").path("seeInternalTools").asBoolean(false); }
    public boolean agentCatalogInPrompt()           { return raw.path("agent").path("catalogInPrompt").asBoolean(false); }
    public List<String> agentToolTags()             { return stringList("agent", "toolTags"); }

    // thinking — the status a channel shows while a chat message is answered; null when absent
    public String  thinkingStatus()                 { return raw.path("thinking").path("status").asText(null); }

    // launch
    public String launchName() { return raw.path("launch").path("name").asText(""); }
    public String[] launchCommand() {
        JsonNode cmd = raw.path("launch").path("command");
        if (!cmd.isArray() || cmd.isEmpty()) return null;
        String[] arr = new String[cmd.size()];
        for (int i = 0; i < cmd.size(); i++) arr[i] = cmd.get(i).asText();
        return arr;
    }

    // capabilities / subscriptions
    public List<JsonNode> capabilities()              { return nodeList("capabilities"); }
    public List<String>   subscribesOrEmpty()         { return stringList("subscribes"); }
    public List<String>   wildcardSubscribesOrEmpty() { return stringList("wildcardSubscribes"); }

    // ── factory ───────────────────────────────────────────────────────────────

    public static PluginConfig load(String jsonPath) throws Exception {
        System.out.println("[EVENT] Loading config: " + jsonPath);
        return new PluginConfig(KernelEvent.MAPPER.readTree(Files.readString(Path.of(jsonPath))));
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private List<JsonNode> nodeList(String field) {
        JsonNode arr = raw.path(field);
        if (!arr.isArray()) return List.of();
        List<JsonNode> out = new ArrayList<>();
        arr.forEach(out::add);
        return List.copyOf(out);
    }

    private List<String> stringList(String field) {
        JsonNode arr = raw.path(field);
        if (!arr.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return List.copyOf(out);
    }

    private List<String> stringList(String section, String field) {
        JsonNode arr = raw.path(section).path(field);
        if (!arr.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return List.copyOf(out);
    }
}
