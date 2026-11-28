///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../agent/Agent.java

import dev.langchain4j.agent.tool.ToolSpecification;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * AgentTests — regression tests for the shared agent runtime (agent/).
 *
 * Run from anywhere:   jbang tests/AgentTests.java
 * Exit code 0 = all passed, 1 = at least one failure.
 *
 * Covers how an agent builds its tool list from the kernel catalog
 * (system.capability.list) — it must never need other plugins' plugin.json files.
 */
public class AgentTests {

    static int passed = 0, failed = 0;

    // Shape of a system.capability.list result as produced by CapabilityInterceptor.
    static final String CATALOG = """
            [
              {"capability":"tool.wiki.lookup","provider":"wiki","type":"tool","live":true,
               "description":"Wikipedia lookup","tags":["research"],
               "inputSchema":{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}},
              {"capability":"log.process","provider":"processor-fast","type":"tool","live":true,"description":"fast"},
              {"capability":"log.process","provider":"processor-thorough","type":"tool","live":true,"description":"thorough"},
              {"capability":"agent.me","provider":"me","type":"agent","live":true,"description":"myself"},
              {"capability":"tool.secret","provider":"vault","type":"system","internal":true,"description":"hidden"},
              {"capability":"system.plugin.list","provider":"plugin-lifecycle","live":true}
            ]
            """;

    public static void main(String[] args) {
        test("tools: one tool per capability, untyped/internal skipped", AgentTests::dedupesAndSkipsUntyped);
        test("tools: own capability and internal ones are hidden",        AgentTests::hidesSelfAndInternal);
        test("tools: toolTags filter and inputSchema mapping",            AgentTests::filtersByTagAndMapsSchema);
        test("tools: empty or invalid catalog yields no tools",           AgentTests::toleratesBadCatalog);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void dedupesAndSkipsUntyped() {
        var tools = SkillLoader.discoverTools(null, CATALOG);
        check(names(tools).equals(List.of("tool_wiki_lookup", "log_process", "agent_me")),
                "unexpected tools: " + names(tools));
        check(tools.toolToCapability().get("log_process").equals("log.process"), "tool → capability mapping");
    }

    static void hidesSelfAndInternal() throws Exception {
        var tools = SkillLoader.discoverTools(config("{\"id\":\"me\",\"type\":\"agent\"}"), CATALOG);
        check(!names(tools).contains("agent_me"),    "own capability hidden");
        check(!names(tools).contains("tool_secret"), "internal capability hidden by default");

        var insider = SkillLoader.discoverTools(
                config("{\"id\":\"me\",\"type\":\"agent\",\"agent\":{\"seeInternalTools\":true}}"), CATALOG);
        check(names(insider).contains("tool_secret"), "seeInternalTools reveals internal capabilities");
    }

    static void filtersByTagAndMapsSchema() throws Exception {
        var tools = SkillLoader.discoverTools(
                config("{\"id\":\"me\",\"type\":\"agent\",\"agent\":{\"toolTags\":[\"research\"]}}"), CATALOG);
        check(names(tools).equals(List.of("tool_wiki_lookup")), "only tagged capability kept: " + names(tools));
        ToolSpecification wiki = tools.specs().get(0);
        check(wiki.description().equals("Wikipedia lookup"), "description mapped");
        check(wiki.parameters().properties().containsKey("query"), "inputSchema property mapped");
        check(wiki.parameters().required().contains("query"), "required field mapped");
    }

    static void toleratesBadCatalog() {
        check(SkillLoader.discoverTools(null, null).specs().isEmpty(), "null catalog");
        check(SkillLoader.discoverTools(null, "").specs().isEmpty(), "blank catalog");
        check(SkillLoader.discoverTools(null, "Error: timeout").specs().isEmpty(), "error text");
        check(SkillLoader.discoverTools(null, "{}").specs().isEmpty(), "non-array JSON");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    static AgentConfig config(String json) throws Exception {
        Path f = Files.createTempFile("agent", ".json");
        Files.writeString(f, json);
        return AgentConfig.load(f.toString());
    }

    static List<String> names(SkillLoader.DiscoveredTools t) {
        return t.specs().stream().map(ToolSpecification::name).toList();
    }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t.getMessage()); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
