// Shared file — included via //SOURCES in Agent.java

import com.fasterxml.jackson.databind.JsonNode;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.*;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;

/**
 * SkillLoader — loads .md files from skillsDir and builds the system prompt.
 * Also builds the tool list from the kernel catalog (system.capability.list).
 */
public class SkillLoader {

    public record DiscoveredTools(List<ToolSpecification> specs, Map<String, String> toolToCapability) {}

    static final String    PERSONA_FILE           = "persona.md"; // loaded first
    static final String    README_FILE            = "README.md";  // for people, never in the prompt

    /** persona.md, every other *.md of skillsDir (subfolders are read on demand), the shared files of agent.include, then the runtime identity. */
    static String loadSystemPrompt(String skillsDir, AgentConfig config) throws Exception {
        Path dir = Path.of(skillsDir);
        if (!Files.isDirectory(dir)) {
            return "You are a helpful assistant.";
        }

        List<Path> mdFiles;
        try (Stream<Path> files = Files.list(dir)) {
            mdFiles = files.filter(p -> p.toString().endsWith(".md") && !p.getFileName().toString().equals(README_FILE))
                    .sorted(Comparator.<Path, Integer>comparing(
                            p -> p.getFileName().toString().equals(PERSONA_FILE) ? 0 : 1)
                            .thenComparing(Comparator.naturalOrder()))
                    .toList();
        }

        StringBuilder sb = new StringBuilder();
        for (Path file : mdFiles) {
            sb.append(Files.readString(file)).append("\n\n");
        }
        if (config != null && config.agent() != null)          // shared with other agents: written once (DRY)
            for (String inc : config.agent().includeOrEmpty()) {
                Path f = dir.resolve(inc).normalize();
                if (Files.isRegularFile(f)) sb.append(Files.readString(f)).append("\n\n");
                else System.err.println("[SKILLLOADER] agent.include not found: " + f);
            }

        sb.append(buildIdentitySection(config, dir.toAbsolutePath().normalize()));

        // Capabilities are passed natively to the model via discoverTools(), so we
        // do NOT append capabilities as raw text in the system prompt.
        return sb.toString().trim();
    }

    // ── Identity section ─────────────────────────────────────────────────────

    static String buildIdentitySection(AgentConfig config, Path skillsDirPath) {
        if (config == null) return "";

        StringBuilder s = new StringBuilder();
        s.append("## Your runtime identity\n\n");
        s.append("- **Agent ID**: `").append(config.id()).append("`\n");
        s.append("- **Type**: ").append(config.type() != null ? config.type() : "agent").append("\n");
        if (config.description() != null)
            s.append("- **Description**: ").append(config.description()).append("\n");
        s.append("- **Runtime**: Java 21 + JBang, MK8 microkernel (LangChain4j low-level function calling)\n");
        s.append("- **Communication**: Unix Domain Socket `").append(KernelEvent.DEFAULT_SOCKET)
         .append("`, length-prefixed JSON frames\n");

        if (skillsDirPath != null) {
            Path absSkills = skillsDirPath.toAbsolutePath().normalize();
            s.append("- **Skills directory**: `").append(absSkills).append("`\n");
            Path root = SessionStore.findProjectRoot(absSkills);
            if (root != null) {
                String ws = System.getenv("MK8_WORKSPACE_DIR");
                s.append("- **Project root**: `").append(root).append("`\n");
                s.append("- **Workspace**: `").append(ws != null && !ws.isBlank() ? Path.of(ws).toAbsolutePath().normalize()
                        : root.resolve("workspace")).append("`\n");
            }
        }

        var caps = config.capabilitiesOrEmpty();
        if (!caps.isEmpty()) {
            s.append("- **Capabilities you expose**:\n");
            for (var cap : caps) {
                s.append("  - `").append(cap.name()).append("`");
                if (cap.description() != null) s.append(" — ").append(cap.description());
                s.append("\n");
            }
        }

        if (config.agent() != null) {
            var a = config.agent();
            s.append("- **Max rounds**: ").append(a.maxRoundsOrDefault()).append("\n");
            s.append("- **Max tool calls**: ").append(a.maxToolCallsOrDefault()).append("\n");
            s.append("- **Max delegations**: ").append(a.maxDelegationsOrDefault()).append("\n");
        }

        if (config.llm() != null)
            s.append("- **LLM model**: `").append(config.llm().modelOrDefault()).append("`\n");

        s.append("\n## Current date, time and location\n\n");
        s.append("- **Timezone**: ").append(TimeZone.getDefault().getID()).append("\n");

        return s.toString();
    }

    static String getDynamicInstruction(AgentConfig config, int round, int toolCallsSoFar) {
        StringBuilder s = new StringBuilder();
        s.append("## Dynamic Context & Warnings\n");
        s.append("- **Current Time**: ").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))).append("\n");

        if (config == null) return s.toString();

        int maxTC = config.agent() != null ? config.agent().maxToolCallsOrDefault() : MissionRunner.DEFAULT_MAX_TOOL_CALLS;
        int maxR  = config.agent() != null ? config.agent().maxRoundsOrDefault() : Integer.MAX_VALUE;
        if (round > 1 && round >= maxR) {
            s.append("\n**→ Final round**: no tools are available now. Produce your final answer from what")
             .append(" you already have, in the output format your instructions require.\n");
        } else if (round == 1 && toolCallsSoFar == 0) {
            s.append("\n**⚠ MANDATORY**: your training data is older than today. For ANY query about current")
             .append(" events, people in roles, recent news, prices or versions — anything that may have changed —")
             .append(" you MUST invoke the appropriate tool/capability BEFORE answering. Do NOT answer from memory.\n");
        } else if (toolCallsSoFar > 0 && toolCallsSoFar >= maxTC - 2) {
            s.append("\n**→ Tool budget nearly exhausted** (").append(toolCallsSoFar)
             .append("/").append(maxTC).append(" calls used).")
             .append(" Do NOT call any more tools. Synthesize the information you have")
             .append(" and produce your final answer now.\n");
        }

        return s.toString().trim();
    }

    // ── Dynamic Tool Discovery ────────────────────────────────────────────────

    /**
     * Builds the agent's tool list from the kernel catalog — the JSON array returned by the
     * built-in capability system.capability.list. The agent never reads other plugins'
     * plugin.json files: the kernel is the single source of truth for what exists.
     */
    public static DiscoveredTools discoverTools(AgentConfig selfConfig, String catalogJson) {
        List<ToolSpecification> list = new ArrayList<>();
        Map<String, String> localMap = new LinkedHashMap<>();
        if (catalogJson == null || catalogJson.isBlank()) return new DiscoveredTools(list, localMap);

        try {
            JsonNode catalog = KernelEvent.MAPPER.readTree(catalogJson);
            if (!catalog.isArray()) return new DiscoveredTools(list, localMap);

            boolean canSeeInternal = selfConfig != null
                    && selfConfig.agent() != null
                    && selfConfig.agent().seeInternalToolsOrDefault();
            List<String> agentTags = (selfConfig != null && selfConfig.agent() != null)
                    ? selfConfig.agent().toolTagsOrDefault() : List.of();
            boolean noTagFilter = agentTags.isEmpty() || agentTags.contains("*");

            for (JsonNode cap : catalog) {
                String capName  = cap.path("capability").asText("");
                String provider = cap.path("provider").asText("");
                String type     = cap.path("type").asText("");

                if (capName.isBlank()) continue;
                if (selfConfig != null && provider.equals(selfConfig.id())) continue;
                if (!"tool".equals(type) && !"agent".equals(type) && !"system".equals(type)) continue;
                if (cap.path("internal").asBoolean(false) && !canSeeInternal) continue;

                if (!noTagFilter) {
                    List<String> capTags = new ArrayList<>();
                    cap.path("tags").forEach(t -> capTags.add(t.asText()));
                    if (capTags.stream().noneMatch(agentTags::contains)) continue;
                }

                // Translate dot to underscore for standard LLM tool schema requirements.
                // Several providers may offer one capability — the LLM sees it once.
                String toolName = capName.replace(".", "_");
                if (localMap.putIfAbsent(toolName, capName) != null) continue;

                try {
                    list.add(ToolSpecification.builder()
                            .name(toolName)
                            .description(cap.path("description").asText("").strip())
                            .parameters(parseInputSchema(cap.path("inputSchema")))
                            .build());
                } catch (Exception e) {          // one bad schema costs that tool only, never the list
                    localMap.remove(toolName);
                    System.err.println("[SKILLLOADER] Skipping " + capName + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            System.err.println("[SKILLLOADER] Error discovering tools: " + e.getMessage());
        }

        return new DiscoveredTools(list, localMap);
    }

    /**
     * One parameter's schema. An array always says what its items are (providers reject an array
     * without items): its declared "items", or text when none is declared. Anything else that is
     * not a number, boolean or enum — objects included — is text (JSON the capability parses).
     */
    private static JsonSchemaElement element(JsonNode prop) {
        String type = prop.path("type").asText("string");
        String desc = prop.path("description").asText("").strip();
        if ("integer".equals(type) || "int".equals(type))
            return JsonIntegerSchema.builder().description(desc).build();
        if ("number".equals(type) || "double".equals(type) || "float".equals(type))
            return JsonNumberSchema.builder().description(desc).build();
        if ("boolean".equals(type))
            return JsonBooleanSchema.builder().description(desc).build();
        if (prop.has("enum")) {
            List<String> enumValues = new ArrayList<>();
            prop.get("enum").forEach(ev -> enumValues.add(ev.asText()));
            return JsonEnumSchema.builder().description(desc).enumValues(enumValues).build();
        }
        if ("array".equals(type)) {
            JsonNode items = prop.path("items");
            return JsonArraySchema.builder().description(desc)
                    .items(items.isObject() ? element(items) : JsonStringSchema.builder().build()).build();
        }
        return JsonStringSchema.builder().description(desc).build();
    }

    private static JsonObjectSchema parseInputSchema(JsonNode inputSchema) {
        JsonObjectSchema.Builder builder = JsonObjectSchema.builder();
        if (inputSchema.isMissingNode() || !inputSchema.isObject()) {
            return builder.build();
        }

        JsonNode props = inputSchema.path("properties");
        if (props.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = props.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                String name = field.getKey();
                JsonNode prop = field.getValue();
                builder.addProperty(name, element(prop));
            }
        }

        JsonNode req = inputSchema.path("required");
        if (req.isArray()) {
            List<String> requiredFields = new ArrayList<>();
            for (JsonNode r : req) {
                requiredFields.add(r.asText());
            }
            builder.required(requiredFields);
        }

        return builder.build();
    }


    // ── Instance wrapper with cache ───────────────────────────────────────────

    private final String instanceSkillsDir;
    private final AgentConfig instanceConfig;
    /** The prompt and tools one mission uses, swapped together; fromCatalog once the kernel catalog was read. */
    record Snapshot(String prompt, DiscoveredTools tools, boolean fromCatalog) {}
    private volatile Snapshot snapshot;

    SkillLoader(String skillsDir, AgentConfig config) throws Exception {
        this.instanceSkillsDir = skillsDir;
        this.instanceConfig    = config;
        this.snapshot          = new Snapshot(loadSystemPrompt(skillsDir, config),
                new DiscoveredTools(List.of(), Map.of()), false);       // filled once connected
    }

    /** Reloads the skill files and rebuilds the tools from a fresh kernel catalog. */
    void refresh(String catalogJson) throws Exception {
        String prompt = loadSystemPrompt(instanceSkillsDir, instanceConfig);
        DiscoveredTools tools = discoverTools(instanceConfig, catalogJson);
        if (instanceConfig.agent() != null && instanceConfig.agent().catalogInPromptOrDefault())
            prompt += "\n\n" + catalogSection(instanceConfig, catalogJson, tools.toolToCapability().values());
        if (instanceConfig.agent() != null && instanceConfig.agent().teamInPromptOrDefault())
            prompt += "\n\n" + teamSection(instanceConfig, catalogJson, tools.toolToCapability().values());
        this.snapshot = new Snapshot(prompt, tools, true);
    }

    /**
     * agent.catalogInPrompt: every capability of the kernel catalog (but this agent's own), as text —
     * name, kind, description and input fields (* = required). For an agent that names
     * capabilities it does not call itself, e.g. the planner writing a DAG. The agent's own tools
     * are marked ✓, so it does not call one it only sees listed (an internal one, another tag).
     */
    static String catalogSection(AgentConfig self, String catalogJson, Collection<String> ownTools) {
        StringBuilder s = new StringBuilder("## Capabilities in the system\n\n"
                + "Every capability in the system (dot-notation names). Those marked ✓ are your own tools; "
                + "reach the others through the specialist that has them, or name them in a plan.\n\n");
        try {
            for (JsonNode cap : KernelEvent.MAPPER.readTree(catalogJson == null ? "[]" : catalogJson)) {
                String name = cap.path("capability").asText("");
                if (name.isBlank() || cap.path("provider").asText("").equals(self.id())) continue;
                Set<String> required = new HashSet<>();
                cap.path("inputSchema").path("required").forEach(r -> required.add(r.asText()));
                List<String> fields = new ArrayList<>();
                cap.path("inputSchema").path("properties").fieldNames()
                        .forEachRemaining(f -> fields.add(required.contains(f) ? f + "*" : f));
                s.append("- `").append(name).append("` (").append(cap.path("type").asText("?")).append(ownTools.contains(name) ? ") ✓ — " : ") — ")
                 .append(cap.path("description").asText("").strip().replace('\n', ' '));
                if (!fields.isEmpty()) s.append(" Input: ").append(String.join(", ", fields)).append(".");
                s.append("\n");
            }
        } catch (Exception e) {
            s.append("(catalog unavailable: ").append(e.getMessage()).append(")\n");
        }
        return s.toString().trim();
    }

    /**
     * agent.teamInPrompt: "The team" — every other agent installed, read from the kernel catalog (never
     * from another plugin's files), one line per agent with its capabilities and their descriptions,
     * which are each agent's own card: what it owns, delivers and does not do. An agent installed or
     * removed shows up or disappears at the next system.catalog.ready. A colleague marked ✓ is one of
     * this agent's tools (it may ask it directly); the others are reached through whoever called.
     */
    static String teamSection(AgentConfig self, String catalogJson, Collection<String> ownTools) {
        Map<String, List<JsonNode>> byAgent = new TreeMap<>();
        try {
            for (JsonNode cap : KernelEvent.MAPPER.readTree(catalogJson == null ? "[]" : catalogJson)) {
                String provider = cap.path("provider").asText("");
                if (!"agent".equals(cap.path("type").asText("")) || provider.isBlank()
                        || cap.path("capability").asText("").isBlank() || provider.equals(self.id())) continue;
                byAgent.computeIfAbsent(provider, k -> new ArrayList<>()).add(cap);
            }
        } catch (Exception e) {
            return "## The team\n\n(catalog unavailable: " + e.getMessage() + ")";
        }
        StringBuilder s = new StringBuilder("## The team — the other agents installed now\n\n");
        if (byAgent.isEmpty()) return s.append("No other agent is installed: I work alone.").toString();
        s.append("Read from the system catalog, so it is always who really exists. Each one's description is "
                + "its own card: what it owns, delivers and does not do. ✓ = one of my tools (I may ask it directly); "
                + "the others I reach through whoever called me.\n\n");
        byAgent.forEach((agent, caps) -> {
            s.append("- **").append(agent).append("**");
            for (JsonNode cap : caps) {
                String name = cap.path("capability").asText();
                s.append("\n  - `").append(name).append("`").append(ownTools.contains(name) ? " ✓" : "")
                 .append(" — ").append(cap.path("description").asText("").strip().replace('\n', ' '));
            }
            s.append("\n");
        });
        return s.toString().trim();
    }

    String systemPrompt()      { return snapshot.prompt(); }
    DiscoveredTools tools()    { return snapshot.tools();  }
    Snapshot snapshot()        { return snapshot; }
}
