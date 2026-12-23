///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../agent/Agent.java
//SOURCES ../projects/t-kiwi/system/plugin-installer/PluginInstallerTool.java
//SOURCES ../kernel/Jbang.java
//SOURCES RecipeApp.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * AgentPluginsTests — the agents of projects/t-kiwi/agents/: each is a plugin.json and its prompt
 * files, run by the shared runtime (agent/). Checks, per agent:
 *   1. plugin.json: valid; launched by agent/Agent.java; persona.md present; only the agent and
 *      thinking keys the runtime reads; capabilities without triggerEvent, answering {result}
 *      (the assistant's chat.respond: {response}); the subscriptions and publications every agent
 *      runtime uses.
 *   2. prompts: every file a prompt names (`x.md`, agents/<id>/…) exists.
 *   4. the team: "The team" comes from the catalog (installed agents only, never itself), each
 *      agent carries its card, team.md names no agent, README.md never reaches the prompt.
 *   3. tools: every tool a prompt names (underscore form, e.g. context_load) is in the tool list
 *      the runtime builds for that agent — SkillLoader.discoverTools over a catalog made from every
 *      Kiwi plugin.json, as the kernel would serve it.
 *
 * Run from the repository root:   jbang tests/AgentPluginsTests.java
 */
public class AgentPluginsTests {

    static final Path ROOT   = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    static Path KIWI   = ROOT.resolve("projects/t-kiwi");      // or the application built from --recipe
    static Path AGENTS = KIWI.resolve("agents");
    static int passed = 0, failed = 0;

    static final Set<String> AGENT_KEYS = Set.of("skillsDir", "maxRounds", "maxDelegations", "maxToolCalls",
            "maxConcurrentMissions", "seeInternalTools", "toolTags", "catalogInPrompt", "toolResultMax", "include", "delegationTimeoutSeconds", "background", "briefing", "teamInPrompt", "reuseAnswers");
    static final List<String> SUBSCRIBES = List.of("capability.bid.request", "capability.result",
            "system.catalog.ready");
    static final List<String> PUBLISHES = List.of("capability.register", "capability.invoke", "capability.result",
            "capability.error", "capability.bid.response", "blackboard.read", "blackboard.write");
    /** A tool name as a prompt writes it: a known prefix, then underscore-joined words. */
    static final Pattern TOOL_NAME = Pattern.compile("(?<![\\w./-])((?:agent|tool|context|budget|system|secret)_[a-z]+(?:_[a-z]+)*)(?![\\w*])");
    static final Pattern FILE_REF  = Pattern.compile("`((?:agents/[\\w./-]+)|(?:[\\w-]+\\.md))`");

    public static void main(String[] args) throws Exception {
        RecipeApp.App app = RecipeApp.of(ROOT, args, false);    // the agents' files: no boot needed
        KIWI = app.dir();
        AGENTS = KIWI.resolve("agents");
        String catalog = catalog();
        List<Path> agents;
        try (Stream<Path> s = Files.list(AGENTS)) {
            agents = s.filter(p -> Files.isRegularFile(p.resolve("plugin.json"))).sorted().toList();
        }
        for (Path a : agents) {
            String id = a.getFileName().toString();
            test(id + ": plugin.json follows the agent contract", () -> contract(a));
            test(id + ": files named in its prompts exist",        () -> fileRefs(a));
            test(id + ": tools named in its prompts are its tools", () -> toolRefs(a, catalog));
        }
        test("team: built from the catalog, every other agent with its card, never itself", () -> teamFromCatalog(catalog));
        test("team: an agent not installed is not on it; none → works alone",       () -> teamFollowsCatalog(catalog));
        test("team: team.md names no agent; README.md stays out of the prompt",     () -> teamRulesOnly());
        test("card: fields parsed; the tool list shows the description without the card", () -> cardOutOfTools(catalog));
        test("team: summary for colleagues, full cards + route table for the front door", () -> teamModes(catalog));
        test("background: a capability tagged background runs in the background",  () -> backgroundTag(catalog));
        test("cards: owns, delivers, ask it for; at most 1200 chars; colleagues by role, never by name", () -> cardRules());
        test("front door: routes from the cards; no specialist's protocol in its own files",       () -> frontDoorGeneric());
        test("by role: no agent's prompt or descriptions name another agent",                  () -> byRole());
        test("plugin routes: a reminder and applying a proposal are in the plugins' descriptions",  () -> pluginRoutes());
        test("incidents: the front door and the troubleshooter can close one that is resolved",   () -> resolveIncident(catalog));
        test("gaps: whoever takes a request no capability serves keeps each gap it closes",      () -> gapLessons(catalog));
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── 4. the team ───────────────────────────────────────────────────────────

    static List<String> agentIds() throws Exception {
        try (Stream<Path> s = Files.list(AGENTS)) {
            return s.filter(p -> Files.isRegularFile(p.resolve("plugin.json"))).map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    static String team(String id, String catalog) throws Exception {
        AgentConfig cfg = AgentConfig.load(AGENTS.resolve(id).resolve("plugin.json").toString());
        return SkillLoader.teamSection(cfg, catalog, SkillLoader.discoverTools(cfg, catalog).toolToCapability().values());
    }

    static void teamFromCatalog(String catalog) throws Exception {
        for (String id : agentIds()) {
            String t = team(id, catalog);
            if (t.contains("- **" + id + "**")) throw new AssertionError(id + " lists itself");
            for (String other : agentIds())
                if (!other.equals(id) && !t.contains("- **" + other + "**")) throw new AssertionError(id + " does not see " + other + ":\n" + t);
            JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(AGENTS.resolve(id).resolve("plugin.json")));
            if (!pj.path("capabilities").path(0).path("description").asText().contains("Team card"))
                throw new AssertionError(id + ": its first capability carries no team card");
        }
        if (!team("writer", catalog).contains("`agent.research` ✓")) throw new AssertionError("the writer's tool researcher is not marked ✓");
    }

    static void teamFollowsCatalog(String catalog) throws Exception {
        ArrayNode without = KernelEvent.MAPPER.createArrayNode();
        for (JsonNode c : KernelEvent.MAPPER.readTree(catalog)) if (!c.path("provider").asText().equals("researcher")) without.add(c);
        String t = team("writer", without.toString());
        if (t.contains("researcher")) throw new AssertionError("a removed agent is still on the team:\n" + t);
        if (!t.contains("- **assistant**")) throw new AssertionError("the others must stay:\n" + t);
        if (!team("writer", "[]").contains("work alone")) throw new AssertionError("no agent → works alone");
    }

    static void teamRulesOnly() throws Exception {
        // In the repository the team's rules are agents/team.md; in an application built from a
        // recipe each agent's package carries them as shared/team.md.
        Path shared = AGENTS.resolve("team.md");
        String rules = Files.readString(Files.isRegularFile(shared) ? shared : AGENTS.resolve("writer/shared/team.md"));
        for (String id : agentIds())
            if (Pattern.compile("\\b" + id + "\\b").matcher(rules).find())
                throw new AssertionError("team.md names the agent " + id + ": who is on the team comes from the catalog");
        Path w = AGENTS.resolve("writer");
        AgentConfig cfg = AgentConfig.load(w.resolve("plugin.json").toString());
        String prompt = SkillLoader.loadSystemPrompt(w.toString(), cfg);
        if (prompt.contains("## Install")) throw new AssertionError("README.md reached the prompt");
        if (!prompt.contains("One owner per case")) throw new AssertionError("the team rules (include) are missing");
    }

    static void cardOutOfTools(String catalog) throws Exception {
        var f = SkillLoader.cardFields("Does x. Team card — owns: the x; delivers: a y; ask it for: x things; "
                + "not for: z — the colleague who does z; how to call: in the background; when my result comes back: relay it; does not: send.");
        if (!f.get("owns").equals("the x") || !f.get("ask it for").equals("x things") || !f.get("not for").contains("colleague who does z")
                || !f.get("does not").equals("send") || f.size() != 7) throw new AssertionError("fields: " + f);
        if (!SkillLoader.cardFields("No card here.").isEmpty()) throw new AssertionError("no card → no fields");
        AgentConfig cfg = AgentConfig.load(AGENTS.resolve("writer/plugin.json").toString());
        var specs = SkillLoader.discoverTools(cfg, catalog).specs();
        var research = specs.stream().filter(t -> t.name().equals("agent_research")).findFirst().orElseThrow();
        if (research.description().contains("Team card") || research.description().isBlank())
            throw new AssertionError("the tool keeps only the description: " + research.description());
    }

    static void teamModes(String catalog) throws Exception {
        String summary = team("writer", catalog);
        if (summary.contains("how to call:") || summary.contains("does not:") || summary.contains("### Routes"))
            throw new AssertionError("colleagues see only the summary:\n" + summary);
        if (!summary.contains("ask it for:")) throw new AssertionError("the summary keeps ask it for:\n" + summary);
        Path tmp = Files.createTempDirectory("front-door");
        ObjectNode pj = (ObjectNode) KernelEvent.MAPPER.readTree(Files.readString(AGENTS.resolve("assistant/plugin.json")));
        ((ObjectNode) pj.path("agent")).put("teamInPrompt", "full");
        Files.writeString(tmp.resolve("plugin.json"), pj.toString());
        AgentConfig door = AgentConfig.load(tmp.resolve("plugin.json").toString());
        String full = SkillLoader.teamSection(door, catalog, SkillLoader.discoverTools(door, catalog).toolToCapability().values());
        if (!full.contains("### Routes to the team") || !full.contains("| **researcher** (`agent.research`) |") || !full.contains("does not:"))
            throw new AssertionError("the front door sees the route table and every field:\n" + full);
        for (String id : agentIds()) if (!id.equals("assistant") && !full.contains("| **" + id + "**"))
            throw new AssertionError("route table misses " + id);
        if (full.contains("| **assistant**")) throw new AssertionError("the front door does not route to itself");
    }

    static final int CARD_MAX = 1200;

    static void cardRules() throws Exception {
        List<String> ids = agentIds(), problems = new ArrayList<>();
        for (String id : ids) {
            if (id.equals("assistant")) continue;                       // the front door: nobody routes to it
            String d = KernelEvent.MAPPER.readTree(Files.readString(AGENTS.resolve(id).resolve("plugin.json")))
                    .path("capabilities").path(0).path("description").asText();
            var f = SkillLoader.cardFields(d);
            for (String k : List.of("owns", "delivers", "ask it for"))
                if (f.get(k) == null || f.get(k).isBlank()) problems.add(id + ": no '" + k + "'");
            String card = d.substring(d.indexOf(SkillLoader.CARD_MARK) + SkillLoader.CARD_MARK.length()).strip();
            if (card.length() > CARD_MAX) problems.add(id + ": card " + card.length() + " chars (max " + CARD_MAX + ")");
            for (String other : ids)
                if (!other.equals(id) && Pattern.compile("\\b" + other + "\\b").matcher(card).find())
                    problems.add(id + ": names the colleague " + other + " (name the role instead)");
        }
        if (!problems.isEmpty()) throw new AssertionError(String.join("; ", problems));
    }

    /** What only a specialist's card may say: how to call it and what to do with its answer. */
    static final List<String> SPECIALIST_PROTOCOL = List.of("action=set_goal", "action=status", "action=propose",
            "action=close", "modify=true", "kind=", "OUTCOME", "Missing:",
            "onceAt", "owner.inform", "lembrete-");                      // a plugin's route lives in its description

    /** A plugin's own route is in its capability description, where every agent that sees the tool reads it. */
    static void pluginRoutes() throws Exception {
        Path sys = AGENTS.getParent().resolve("system");
        String routine = describe(sys.resolve("workflow/plugin.json"), "system.workflow.routine.save");
        String apply   = describe(sys.resolve("plugin-installer/plugin.json"), "tool.plugin.apply");
        for (String k : List.of("lembrete-", "onceAt", "owner.inform"))
            if (!routine.contains(k)) throw new AssertionError("routine.save does not say how to set a reminder: " + k);
        for (String k : List.of("aplique", "system.workflow.submit", "proposalId"))
            if (!apply.contains(k)) throw new AssertionError("tool.plugin.apply does not say how the owner applies a proposal: " + k);
        String rollback = describe(sys.resolve("plugin-installer/plugin.json"), "tool.plugin.rollback");
        for (String k : List.of("reverta", "system.workflow.submit", "proposalId"))
            if (!rollback.contains(k)) throw new AssertionError("tool.plugin.rollback does not say how the owner rolls a proposal back: " + k);
        if (!Files.readString(AGENTS.resolve("assistant/persona.md")).contains("tool.plugin.rollback"))
            throw new AssertionError("the front door has no route for \"reverta a proposta\"");
        String solver = Files.readString(AGENTS.resolve("troubleshooter/persona.md"));
        if (solver.contains("previous/") || !solver.contains("reverta a proposta"))
            throw new AssertionError("the troubleshooter must offer the rollback by its words, not a folder no capability restores");
        for (String kind : List.of("`tool <plugin id>`", "`agent <agent id>`", "`route <where it went>`"))
            if (!solver.contains(kind)) throw new AssertionError("the troubleshooter's counted lessons do not name the kind " + kind);
        if (!solver.contains("counted: true, content: \"<kind> <name>:"))
            throw new AssertionError("the troubleshooter's other lessons must be counted, their theme starting with the kind");
    }

    static void resolveIncident(String catalog) throws Exception {
        for (String id : List.of("assistant", "troubleshooter")) {
            AgentConfig cfg = AgentConfig.load(AGENTS.resolve(id).resolve("plugin.json").toString());
            if (!SkillLoader.discoverTools(cfg, catalog).toolToCapability().containsValue("system.triage.resolve"))
                throw new AssertionError(id + " does not get system.triage.resolve");
        }
        if (!Files.readString(AGENTS.resolve("troubleshooter/persona.md")).contains("system_triage_resolve"))
            throw new AssertionError("the troubleshooter does not close an incident it shows resolved");
    }

    /**
     * Whoever takes a request no capability serves (an input "kind" that offers "request") keeps
     * each gap it closes as a lesson, and every lesson comes back in a briefing: found by contract,
     * not by name.
     */
    static void gapLessons(String catalog) throws Exception {
        int found = 0;
        for (String id : agentIds()) {
            Path dir = AGENTS.resolve(id);
            JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(dir.resolve("plugin.json")));
            boolean takesRequests = false;
            for (JsonNode c : pj.path("capabilities"))
                for (JsonNode k : c.path("inputSchema").path("properties").path("kind").path("enum"))
                    takesRequests |= k.asText().equals("request");
            if (!takesRequests) continue;
            found++;
            AgentConfig cfg = AgentConfig.load(dir.resolve("plugin.json").toString());
            String saver = pj.path("agent").path("briefing").path("capability").asText();
            if (!"lessons".equals(pj.path("agent").path("briefing").path("input").path("scope").asText()))
                throw new AssertionError(id + " takes requests but gets no lessons in its briefing");
            String save = saver.replaceAll("\\.[^.]+$", ".save");
            if (!SkillLoader.discoverTools(cfg, catalog).toolToCapability().containsValue(save))
                throw new AssertionError(id + " takes requests but cannot save a lesson (" + save + ")");
            StringBuilder prompt = new StringBuilder();
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : s.filter(p -> p.toString().endsWith(".md") && !p.getFileName().toString().equals("README.md")).toList())
                    prompt.append(Files.readString(p));
            }
            String text = prompt.toString();
            if (!text.contains(save.replace('.', '_') + " {scope: \"lessons\", counted: true, content: \"gap "))
                throw new AssertionError(id + " takes requests but does not keep (counted) the gaps it closes as lessons");
            // What the prompt relies on is the saver's contract, read from whoever provides it.
            JsonNode schema = capability(save);
            if (!schema.path("inputSchema").path("properties").has("counted"))
                throw new AssertionError(save + " has no 'counted' input, which " + id + " uses");
            for (String answer : List.of("seen", "recurring"))
                if (!schema.path("description").asText().contains(answer))
                    throw new AssertionError(save + " does not describe '" + answer + "' in its answer");
            if (!text.contains("`recurring: true`"))
                throw new AssertionError(id + " does not act on a gap that recurs");
            if (text.matches("(?s).*\\b(after|reaches?|times?)\\s+\\d+.*recurr.*"))
                throw new AssertionError(id + " writes the number of repetitions in its prompt: it belongs to the saver's config");
        }
        if (found == 0) throw new AssertionError("no agent takes requests no capability serves");
    }

    /** A capability's declaration, from whichever plugin of the application provides it. */
    static JsonNode capability(String name) throws Exception {
        try (Stream<Path> s = Files.walk(KIWI, 3)) {
            for (Path pj : s.filter(p -> p.getFileName().toString().equals("plugin.json")).toList())
                for (JsonNode c : KernelEvent.MAPPER.readTree(Files.readString(pj)).path("capabilities"))
                    if (name.equals(c.path("name").asText())) return c;
        }
        throw new AssertionError("no plugin provides " + name);
    }

    static String describe(Path pluginJson, String cap) throws Exception {
        for (JsonNode c : KernelEvent.MAPPER.readTree(Files.readString(pluginJson)).path("capabilities"))
            if (cap.equals(c.path("name").asText())) return c.path("description").asText();
        throw new AssertionError(cap + " not in " + pluginJson);
    }

    static void frontDoorGeneric() throws Exception {
        Path door = AGENTS.resolve("assistant");
        JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(door.resolve("plugin.json")));
        if (!"full".equals(pj.path("agent").path("teamInPrompt").asText()))
            throw new AssertionError("the front door sees the full cards and the route table (teamInPrompt \"full\")");
        if (pj.path("agent").has("background"))
            throw new AssertionError("who runs in the background is the callee's to declare (tag background), not a list in the front door");
        StringBuilder text = new StringBuilder();
        for (String f : List.of("persona.md", "mind.md", "workspace.md")) text.append(Files.readString(door.resolve(f)));
        pj.path("eventTriggers").forEach(t -> text.append(t.path("promptTemplate").asText()));
        List<String> found = SPECIALIST_PROTOCOL.stream().filter(k -> text.toString().contains(k)).toList();
        if (!found.isEmpty()) throw new AssertionError("the front door describes a specialist's protocol " + found + ": it belongs in that card");
        if (!Files.readString(door.resolve("persona.md")).contains("**RT Team**"))
            throw new AssertionError("the persona routes to the team through the cards (RT)");
    }

    /** What reaches an agent's prompt from its own files: top-level *.md and its capability descriptions. */
    static void byRole() throws Exception {
        List<String> ids = agentIds(), problems = new ArrayList<>();
        for (String id : ids) {
            Path dir = AGENTS.resolve(id);
            StringBuilder text = new StringBuilder();
            try (Stream<Path> s = Files.list(dir)) {
                for (Path f : s.filter(f -> f.toString().endsWith(".md") && !f.getFileName().toString().equals("README.md")).toList())
                    text.append(Files.readString(f)).append('\n');
            }
            KernelEvent.MAPPER.readTree(Files.readString(dir.resolve("plugin.json"))).path("capabilities")
                    .forEach(c -> text.append(c.path("description").asText()).append('\n'));
            for (String other : ids)
                if (!other.equals(id) && Pattern.compile("(?i)\\b" + other + "\\b").matcher(text).find())
                    problems.add(id + " names " + other);
        }
        if (!problems.isEmpty())
            throw new AssertionError("name the role, not the agent (an app may not have it, or call it otherwise): " + problems);
    }

    static void backgroundTag(String catalog) throws Exception {
        ArrayNode cat = (ArrayNode) KernelEvent.MAPPER.readTree(catalog);
        for (JsonNode c : cat) if (c.path("capability").asText().equals("agent.write")) ((ObjectNode) c).putArray("tags").add("writing").add("background");
        AgentConfig cfg = AgentConfig.load(AGENTS.resolve("assistant/plugin.json").toString());
        var dt = SkillLoader.discoverTools(cfg, cat.toString());
        if (!dt.background().contains("agent.write") || dt.background().contains("agent.research"))
            throw new AssertionError("background from tags: " + dt.background());
    }

    // ── 1. plugin.json ────────────────────────────────────────────────────────

    static void contract(Path dir) throws Exception {
        JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(dir.resolve("plugin.json")));
        PluginInstallerTool.parseAndValidatePluginJson(pj.toString());
        String id = pj.path("id").asText();
        List<String> problems = new ArrayList<>();
        if (!id.equals(dir.getFileName().toString())) problems.add("id differs from the folder");
        if (!"agent".equals(pj.path("type").asText())) problems.add("type is not agent");
        if (!pj.path("launch").path("command").toString().equals("[\"jbang\",\"../../../../agent/Agent.java\",\".\"]"))
            problems.add("launch.command is not the shared runtime");
        if (!Files.isRegularFile(dir.resolve("persona.md"))) problems.add("no persona.md");
        pj.path("agent").fieldNames().forEachRemaining(k -> { if (!AGENT_KEYS.contains(k)) problems.add("agent." + k + " is read by nothing"); });
        pj.path("thinking").fieldNames().forEachRemaining(k -> { if (!k.equals("status")) problems.add("thinking." + k + " is read by nothing"); });
        if (pj.has("wildcardSubscribes")) problems.add("wildcardSubscribes: the agent runtime ignores those events");
        if (texts(pj.path("subscribes")).contains("system.error"))
            problems.add("subscribes system.error: the agent runtime ignores it (channels and the heartbeat handle it)");
        Set<String> subs = texts(pj.path("subscribes")), pubs = texts(pj.path("publishes"));
        if (!subs.contains("message." + id)) problems.add("does not subscribe message." + id);
        for (String s : SUBSCRIBES) if (!subs.contains(s)) problems.add("does not subscribe " + s);
        for (String p : PUBLISHES)  if (!pubs.contains(p)) problems.add("does not publish " + p);
        for (JsonNode inc : pj.path("agent").path("include"))
            if (!Files.isRegularFile(dir.resolve(inc.asText()).normalize())) problems.add("agent.include not found: " + inc.asText());
        if (!pj.path("agent").path("include").toString().contains("team.md")) problems.add("does not include the team rules (../team.md)");
        if (pj.path("agent").path("maxDelegations").asInt(3) > 0 && !pubs.contains("chat.thinking"))
            problems.add("delegates but does not publish chat.thinking (the owner's status line)");
        for (JsonNode cap : pj.path("capabilities")) {
            String name = cap.path("name").asText();
            if (cap.has("triggerEvent")) problems.add(name + ": an agent capability has no triggerEvent");
            String expected = "chat.respond".equals(name) ? "response" : "result";
            Set<String> out = new HashSet<>();
            cap.path("outputSchema").path("properties").fieldNames().forEachRemaining(out::add);
            if (!out.equals(Set.of(expected))) problems.add(name + ": outputSchema must be {" + expected + "} (what the runtime answers), is " + out);
        }
        if (!problems.isEmpty()) throw new AssertionError(String.join("; ", problems));
    }

    // ── 2. Files named in the prompts ─────────────────────────────────────────

    static void fileRefs(Path dir) throws Exception {
        List<String> missing = new ArrayList<>();
        for (Path md : prompts(dir)) {
            var m = FILE_REF.matcher(Files.readString(md));
            while (m.find()) {
                String ref = m.group(1);
                if (ref.contains("<") || ref.contains("*")) continue;
                boolean found = ref.startsWith("agents/") ? Files.exists(KIWI.resolve(ref)) : existsUnder(dir, ref);
                if (!found) missing.add(md.getFileName() + " → " + ref);
            }
        }
        if (!missing.isEmpty()) throw new AssertionError("not found: " + missing);
    }

    /** A bare file name may live in the agent's folder or one of its subfolders (refs/, templates/). */
    static boolean existsUnder(Path dir, String name) throws Exception {
        try (Stream<Path> w = Files.walk(dir, 2)) { return w.anyMatch(p -> p.getFileName().toString().equals(name)); }
    }

    // ── 3. Tools named in the prompts ─────────────────────────────────────────

    static void toolRefs(Path dir, String catalog) throws Exception {
        AgentConfig cfg = AgentConfig.load(dir.resolve("plugin.json").toString());
        Set<String> tools = SkillLoader.discoverTools(cfg, catalog).toolToCapability().keySet();
        Set<String> all = new HashSet<>();
        for (JsonNode c : KernelEvent.MAPPER.readTree(catalog)) all.add(c.path("capability").asText().replace('.', '_'));
        List<String> unseen = new ArrayList<>();
        for (Path md : prompts(dir)) {
            var m = TOOL_NAME.matcher(Files.readString(md));
            while (m.find())
                if (all.contains(m.group(1)) && !tools.contains(m.group(1)) && !unseen.contains(m.group(1))) unseen.add(m.group(1));
        }
        if (!unseen.isEmpty()) throw new AssertionError("named in the prompts but not in its tool list: " + unseen
                + " (toolTags " + cfg.agent().toolTagsOrDefault() + ")");
    }

    /** The kernel catalog as system.capability.list serves it, from every Kiwi plugin.json. */
    static String catalog() throws Exception {
        ArrayNode out = KernelEvent.MAPPER.createArrayNode();
        try (Stream<Path> w = Files.walk(KIWI, 3)) {
            for (Path f : w.filter(p -> p.getFileName().toString().equals("plugin.json"))
                    .filter(p -> !KIWI.relativize(p).toString().replace('\\', '/').matches(".*(^|/)(_|\\.|data/).*")).toList()) {
                JsonNode pj = KernelEvent.MAPPER.readTree(Files.readString(f));
                for (JsonNode c : pj.path("capabilities")) {
                    ObjectNode e = out.addObject();
                    e.put("capability", c.path("name").asText());
                    e.put("provider", pj.path("id").asText());
                    e.put("type", pj.path("type").asText());
                    e.put("description", c.path("description").asText(""));
                    e.set("inputSchema", c.path("inputSchema"));
                    e.set("tags", c.path("tags"));
                    if (c.path("internal").asBoolean(false)) e.put("internal", true);
                }
            }
        }
        return out.toString();
    }

    /** The prompt files of an agent: its top-level *.md and its agent.include files (what the runtime loads). */
    static List<Path> prompts(Path dir) throws Exception {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) { s.filter(p -> p.toString().endsWith(".md") && !p.getFileName().toString().equals("README.md")).sorted().forEach(out::add); }
        for (JsonNode inc : KernelEvent.MAPPER.readTree(Files.readString(dir.resolve("plugin.json"))).path("agent").path("include")) {
            Path f = dir.resolve(inc.asText()).normalize();
            if (Files.isRegularFile(f)) out.add(f);
        }
        return out;
    }

    static Set<String> texts(JsonNode a) { Set<String> s = new HashSet<>(); a.forEach(n -> s.add(n.asText())); return s; }

    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try { b.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t.getMessage()); }
    }
}
