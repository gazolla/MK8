///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../kernel/Kernel.java
//SOURCES ../kernel/interceptors/skill/SkillScopeInterceptor.java
//SOURCES ../launcher/Boot.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * SkillScopeTests — the kernel's SkillScopeInterceptor: every call an agent makes is told apart by mission.
 *
 *   jbang tests/SkillScopeTests.java            # the rules, then the real system
 *   jbang tests/SkillScopeTests.java --unit     # the rules only
 *
 * The real system is an application of its own (its own socket, folders and data, removed at the end) started
 * by the launcher: the interceptor declared in app.json, two agents of the platform's runtime and one tool.
 * Their LLM is a local server that repeats a mark each conversation carries, so what the interceptor says can
 * be compared, call by call, with whose call it really was.
 */
public class SkillScopeTests {

    static int passed = 0, failed = 0;

    public static void main(String[] args) throws Exception {
        test("a request's calls belong to it, and it ends with the answer", SkillScopeTests::request);
        test("a conversation's calls belong to its turn",                   SkillScopeTests::turn);
        test("two conversations at once are told apart",                    SkillScopeTests::twoTraces);
        test("the same agent asked twice in one trace: ambiguous, attributed to none", SkillScopeTests::ambiguous);
        test("a re-routed copy of a request counts once",                   SkillScopeTests::copies);
        test("only the agent that answered did the mission (an auction)",   SkillScopeTests::auction);
        test("only the agent itself ends its mission",                      SkillScopeTests::impostor);
        test("an error ends it too; a second answer is ignored",            SkillScopeTests::errorEnds);
        test("no traceId: not attributed, nothing remembered",              SkillScopeTests::untraced);
        test("what is not an agent's is not followed",                      SkillScopeTests::notAnAgent);
        test("an unanswered mission is forgotten and reported",             SkillScopeTests::expires);
        test("never consumes and never throws, whatever arrives",           SkillScopeTests::neverBreaks);
        test("reports names and ids only, never what was said",             SkillScopeTests::noContent);
        test("agents come from the manifests; a broken one costs only itself", SkillScopeTests::fromManifests);
        test("an invalid limit is refused and says which value to fix",     SkillScopeTests::badLimit);
        if (!List.of(args).contains("--unit"))
            test("the real system: 50 missions, conversations at once",     SkillScopeTests::realSystem);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── the rules ─────────────────────────────────────────────────────────────

    static void request() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        ix.intercept(invoke("researcher", "tool.search", "c1", "t1"), null);
        ix.intercept(invoke("researcher", "tool.fetch", "c2", "t1"), null);
        ix.intercept(answer("capability.result", "tool-search", "c1", "t1"), null);
        check(bus.routed.isEmpty(), "a tool's answer ends nothing: " + bus.routed);
        ix.intercept(answer("capability.result", "researcher", "r1", "t1"), null);
        JsonNode m = finished("researcher");
        check(m.path("mission").asText().equals("r1") && !m.path("turn").asBoolean() && m.path("outcome").asText().equals("ok"), "" + m);
        check(calls(m).equals(Map.of("c1", "tool.search", "c2", "tool.fetch")), "its calls: " + m);
        check(ix.following() == 1, "only the assistant's turn is still open: " + ix.following());
    }

    static void turn() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("assistant", "tool.time", "c1", "t1"), null);
        ix.intercept(answer("chat.response", "assistant", null, "t1"), null);
        JsonNode m = finished("assistant");
        check(m.path("turn").asBoolean() && calls(m).equals(Map.of("c1", "tool.time")), "" + m);
        check(ix.following() == 0, "nothing left");
    }

    static void twoTraces() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        ix.intercept(invoke("assistant", "agent.research", "r2", "t2"), null);
        ix.intercept(invoke("researcher", "tool.search", "c2", "t2"), null);
        ix.intercept(invoke("researcher", "tool.search", "c1", "t1"), null);
        ix.intercept(answer("capability.result", "researcher", "r1", "t1"), null);
        ix.intercept(answer("capability.result", "researcher", "r2", "t2"), null);
        for (JsonNode m : missions())
            check(calls(m).keySet().equals(Set.of(m.path("mission").asText().replace("r", "c"))) && m.path("ambiguous").asInt() == 0, "" + m);
        check(missions().size() == 2, "both ended: " + missions());
    }

    static void ambiguous() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        ix.intercept(invoke("assistant", "agent.research", "r2", "t1"), null);
        ix.intercept(invoke("researcher", "tool.search", "c1", "t1"), null);
        ix.intercept(answer("capability.result", "researcher", "r1", "t1"), null);
        ix.intercept(invoke("researcher", "tool.search", "c2", "t1"), null);
        ix.intercept(answer("capability.result", "researcher", "r2", "t1"), null);
        var m = missions();
        check(calls(m.get(0)).isEmpty() && m.get(0).path("ambiguous").asInt() == 1, "the first: " + m.get(0));
        check(calls(m.get(1)).equals(Map.of("c2", "tool.search")) && m.get(1).path("ambiguous").asInt() == 1, "alone again, the second is clear: " + m.get(1));
    }

    static void copies() throws Exception {
        var ix = interceptor();
        for (int i = 0; i < 2; i++) ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        for (int i = 0; i < 2; i++) ix.intercept(invoke("researcher", "tool.search", "c1", "t1"), null);
        ix.intercept(answer("capability.result", "researcher", "r1", "t1"), null);
        JsonNode m = finished("researcher");
        check(m.path("ambiguous").asInt() == 0 && calls(m).size() == 1, "" + m);
    }

    static void auction() throws Exception {
        var ix = interceptor();
        ix.configure(Map.of("assistant", Set.of("chat.respond"), "fast", Set.of("agent.sum"), "slow", Set.of("agent.sum")));
        ix.intercept(invoke("assistant", "agent.sum", "r1", "t1"), null);
        ix.intercept(invoke("fast", "tool.compute", "c1", "t1"), null);
        ix.intercept(answer("capability.result", "fast", "r1", "t1"), null);
        check(missions().size() == 1 && calls(finished("fast")).size() == 1, "one mission, the winner's: " + missions());
        check(ix.following() == 1, "the other bidder's is not left behind: " + ix.following());
    }

    static void impostor() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        ix.intercept(answer("capability.result", "tool-search", "r1", "t1"), null);
        ix.intercept(answer("chat.response", "tool-search", null, "t1"), null);
        check(bus.routed.isEmpty() && ix.following() == 2, "still open: " + bus.routed);
    }

    static void errorEnds() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        ix.intercept(answer("capability.error", "researcher", "r1", "t1"), null);
        ix.intercept(answer("capability.result", "researcher", "r1", "t1"), null);
        check(missions().size() == 1 && finished("researcher").path("outcome").asText().equals("error"), "" + missions());
    }

    static void untraced() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("researcher", "tool.search", "c1", null), null);
        ix.intercept(invoke("assistant", "agent.research", "r1", null), null);
        ix.intercept(answer("chat.response", "assistant", null, null), null);
        check(ix.following() == 0 && bus.routed.isEmpty(), "nothing followed");
    }

    static void notAnAgent() throws Exception {
        var ix = interceptor();
        ix.intercept(invoke("heartbeat", "tool.search", "c1", "t1"), null);
        ix.intercept(invoke("researcher", "tool.search", null, "t1"), null);
        check(ix.following() == 0, "neither a system plugin nor a call nobody could answer");
    }

    static void expires() throws Exception {
        bus = new Bus();
        var ix = new SkillScopeInterceptor(bus, null, 60);
        ix.configure(AGENTS);
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        Thread.sleep(120);
        ix.intercept(answer("capability.result", "tool-search", "x", "t9"), null);          // any event will do
        check(ix.following() == 0 && missions().size() == 2, "both gone: " + missions());
        for (JsonNode m : missions()) check(m.path("outcome").asText().equals("expired"), "" + m);
    }

    static void neverBreaks() throws Exception {
        var ix = interceptor();
        for (String type : ix.subscribes())
            for (String payload : Arrays.asList(null, "", "not json", "[]", "{}", "{\"name\":7}", "{\"name\":\"agent.research\"}")) {
                check(!ix.intercept(new KernelEvent("i", type, payload, null, "assistant", "c", null, null, null, "t", null), null), "consumed " + type);
                check(!ix.intercept(new KernelEvent("i", type, payload, null, null, null, null, null, null, null, null), null), "consumed " + type);
            }
        bus.broken = true;
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        check(!ix.intercept(answer("capability.result", "researcher", "r1", "t1"), null), "a bus that fails costs only the report");
    }

    static void noContent() throws Exception {
        var ix = interceptor();
        String secret = "{\"name\":\"tool.search\",\"input\":{\"q\":\"segredo-do-dono\"}}";
        ix.intercept(invoke("assistant", "agent.research", "r1", "t1"), null);
        ix.intercept(new KernelEvent("i", "capability.invoke", secret, null, "researcher", "c1", "tg-77", null, null, "t1", null), null);
        ix.intercept(new KernelEvent("i", "capability.result", "{\"result\":\"segredo-do-dono\"}", null, "researcher", "r1", "tg-77", null, null, "t1", null), null);
        String said = finished("researcher").toString();
        check(said.contains("tool.search") && !said.contains("segredo") && !said.contains("tg-77"), said);
    }

    static void fromManifests() throws Exception {
        Path root = Files.createTempDirectory("mk8scope");
        try {
            write(root.resolve("agents/researcher/plugin.json"), "{\"id\":\"researcher\",\"type\":\"agent\",\"capabilities\":[{\"name\":\"agent.research\"}]}");
            write(root.resolve("tools/search/plugin.json"), "{\"id\":\"search\",\"type\":\"tool\",\"capabilities\":[{\"name\":\"tool.search\"}]}");
            write(root.resolve("agents/broken/plugin.json"), "{\"id\":");
            bus = new Bus();
            var ix = new SkillScopeInterceptor(bus, new KernelConfig(root, null), 60_000);
            ix.onStart();
            ix.intercept(invoke("search", "tool.other", "c0", "t1"), null);
            ix.intercept(invoke("console", "agent.research", "r1", "t1"), null);
            check(ix.following() == 1, "the agent's request only: " + ix.following());
            write(root.resolve("agents/writer/plugin.json"), "{\"id\":\"writer\",\"type\":\"agent\",\"capabilities\":[{\"name\":\"agent.write\"}]}");
            ix.intercept(KernelEvent.of("system.catalog.ready", "{}", "kernel"), null);
            ix.intercept(invoke("console", "agent.write", "r2", "t2"), null);
            check(ix.following() == 2, "an agent installed later is known: " + ix.following());
        } finally { delete(root); }
    }

    static void badLimit() {
        check(SkillScopeInterceptor.ttlSeconds(null) == 3600 && SkillScopeInterceptor.ttlSeconds(" 90 ") == 90, "default and set");
        for (String bad : List.of("0", "-5", "1h", "1.5", "99999999999999999999", "" + Long.MAX_VALUE))
            try { SkillScopeInterceptor.ttlSeconds(bad); check(false, "accepted " + bad); }
            catch (IllegalArgumentException e) { check(e.getMessage().contains("MK8_SKILL_SCOPE_TTL_SECONDS") && e.getMessage().contains(bad), e.getMessage()); }
    }

    // ── the real system ───────────────────────────────────────────────────────

    static final int CONVERSATIONS = 20, DIRECT = 10;        // 20 turns + 20 delegations + 10 requests = 50 missions
    static final long BOOT_MS = 240_000, MISSIONS_MS = 120_000;
    static final Pattern MARK = Pattern.compile("m\\d{3}");

    static void realSystem() throws Exception {
        Path root = root(), tmp = Files.createTempDirectory("mk8scope");
        String app = "skill-scope-test-" + ProcessHandle.current().pid();
        Path dir = root.resolve("projects").resolve(app);
        HttpServer llm = fakeLlm();
        Process boot = null;
        boolean ok = false;
        try {
            application(dir, llm.getAddress().getPort());
            var pb = new ProcessBuilder(Jbang.cmd("jbang", "launcher/Boot.java", "--dev", "--app=" + app, "--no-onboard", "--strict-interceptors"))
                    .directory(root.toFile()).redirectErrorStream(true).redirectOutput(tmp.resolve("boot.log").toFile());
            Path sock = tmp.resolve("k.sock");
            pb.environment().put("MK8_SOCKET", sock.toString());
            for (String v : Boot.INSTANCE_VARS) pb.environment().put(v, tmp.resolve(v.toLowerCase(Locale.ROOT)).toString());
            boot = pb.start();
            long until = System.currentTimeMillis() + BOOT_MS;
            while (!Files.readString(tmp.resolve("boot.log")).contains("All components started")) {
                check(boot.isAlive() && System.currentTimeMillis() < until, "the system did not start");
                Thread.sleep(500);
            }
            try (var bus = new Observer(sock)) {
                while (!bus.live("agent.alpha", "agent.beta", "tool.echo")) {
                    check(System.currentTimeMillis() < until, "the agents did not register");
                    Thread.sleep(500);
                }
                Thread.sleep(3_000);                          // the agents read the catalog
                missionsAreToldApart(bus);
                overlapIsReported(bus);
            }
            ok = true;
        } finally {
            if (boot != null) ProcessTree.stop(boot, 10_000);
            llm.stop(0);
            delete(dir);
            if (ok) delete(tmp); else System.out.println("        logs kept in " + tmp);
        }
    }

    static void missionsAreToldApart(Observer bus) throws Exception {
        Map<String, String> markOf = new HashMap<>();                                       // mission id → its mark
        for (int i = 0; i < CONVERSATIONS; i++) {
            String mark = "m%03d".formatted(i), trace = "trace-" + mark;
            markOf.put("turn:" + trace, mark);
            bus.send(new KernelEvent(id(), "chat.prompt", "{\"text\":\"do " + mark + "\"}", null, bus.id, null, "s-" + mark, null, null, trace, trace));
        }
        for (int i = 0; i < DIRECT; i++) {
            String mark = "m%03d".formatted(100 + i);
            markOf.put("req-" + mark, mark);                                                // an observer is not shown its own
            bus.send(new KernelEvent(id(), "capability.invoke", "{\"name\":\"agent.beta\",\"input\":{\"task\":\"do " + mark + "\"}}", null,
                    bus.id, "req-" + mark, "d-" + mark, null, null, "trace-" + mark, null));
        }
        int expected = 2 * CONVERSATIONS + DIRECT;
        List<JsonNode> done = bus.missions(expected, MISSIONS_MS);
        check(done.size() == expected, done.size() + " of " + expected + " missions ended");

        // The truth, from the traffic itself: whose mark each request and each call carries.
        Map<String, String> callMark = new HashMap<>(), callAgent = new HashMap<>();
        for (KernelEvent e : bus.seen) {
            if (!"capability.invoke".equals(e.type())) continue;
            String mark = lastMark(e.payload());
            boolean agent = Set.of("alpha", "beta").contains(e.source());
            if (mark == null) { check(!agent || e.traceId() == null, "an agent's call with no mark: " + e); continue; }
            markOf.put(e.correlationId(), mark);
            if (agent) { callMark.put(e.correlationId(), mark); callAgent.put(e.correlationId(), e.source()); }
        }
        // alpha: briefing, tool, delegation; beta: briefing and two tools in one round
        int calls = CONVERSATIONS * (3 + 3) + DIRECT * 3;
        check(callMark.size() == calls, "calls made: " + callMark.size() + " of " + calls);
        Set<String> attributed = new HashSet<>();
        for (JsonNode m : done) {
            check(m.path("ambiguous").asInt() == 0 && m.path("outcome").asText().equals("ok"), "" + m);
            for (String corr : calls(m).keySet()) {
                check(attributed.add(corr), "attributed twice: " + corr);
                check(markOf.containsKey(m.path("mission").asText()), "a mission nobody asked for: " + m);
                check(markOf.get(m.path("mission").asText()).equals(callMark.get(corr))
                        && m.path("agent").asText().equals(callAgent.get(corr)), "someone else's call " + corr + " in " + m);
            }
        }
        check(attributed.equals(callMark.keySet()), "calls attributed: " + attributed.size() + " of " + calls);
        int atOnce = bus.mostAtOnce();
        check(atOnce >= 5, "conversations at once: only " + atOnce);
        System.out.println("        " + expected + " missions, " + calls + " calls, all attributed to the right one; up to "
                + atOnce + " missions at once");
    }

    /** The known limit, seen in the real system: one agent asked twice at once in one trace. */
    static void overlapIsReported(Observer bus) throws Exception {
        int before = bus.missions(0, 0).size();
        for (String mark : List.of("m201", "m202"))
            bus.send(new KernelEvent(id(), "capability.invoke", "{\"name\":\"agent.beta\",\"input\":{\"task\":\"do " + mark + "\"}}", null,
                    bus.id, "req-" + mark, "o-" + mark, null, null, "trace-overlap", null));
        var both = bus.missions(before + 2, MISSIONS_MS);
        both = both.subList(before, both.size());
        check(both.size() == 2, "both ended: " + both);
        int ambiguous = both.stream().mapToInt(m -> m.path("ambiguous").asInt()).max().orElse(0);
        check(ambiguous > 0, "the overlap was not reported: " + both);
        for (JsonNode m : both) for (String corr : calls(m).keySet()) {
            String mark = bus.seen.stream().filter(e -> "capability.invoke".equals(e.type()) && corr.equals(e.correlationId()))
                    .map(e -> lastMark(e.payload())).findFirst().orElse(null);
            check(m.path("mission").asText().equals("req-" + mark), "guessed wrong: " + corr + " in " + m);
        }
        System.out.println("        one agent asked twice in one trace: " + ambiguous + " ambiguous calls, none given to the wrong mission");
    }

    /** An application with the interceptor in its app.json, as an owner would declare it. */
    static void application(Path dir, int llmPort) throws Exception {
        write(dir.resolve("app.json"), """
                {"name": "skill-scope-test", "kernel": {
                   "extraSources": ["interceptors/skill/SkillScopeInterceptor.java"],
                   "interceptors": ["after:AccessInterceptor:SkillScopeInterceptor"]}}
                """);
        for (String a : List.of("alpha", "beta")) {
            write(dir.resolve("agents/" + a + "/persona.md"), "# I am " + a.toUpperCase(Locale.ROOT) + "\n");
            write(dir.resolve("agents/" + a + "/plugin.json"), """
                    {"id": "%1$s", "type": "agent", "version": "1.0.0", "description": "Test agent %1$s.",
                     "lifecycle": {"mode": "persistent"},
                     "llm": {"baseUrl": "http://127.0.0.1:%2$d/v1", "apiKeyEnv": "", "model": "m"},
                     "agent": {"skillsDir": ".", "maxRounds": 6, "maxToolCalls": 6, "maxDelegations": 3, "maxConcurrentMissions": 60,
                               "briefing": {"capability": "tool.echo", "input": {}, "title": "Briefing"}},
                     "capabilities": [{"name": "agent.%1$s", "description": "Does what is asked.", "bidWeight": 1.0,
                        "inputSchema": {"properties": {"task": {"type": "string"}}, "required": ["task"]}}],
                     "subscribes": [%3$s"message.%1$s", "capability.bid.request", "capability.result", "capability.error", "system.catalog.ready"],
                     "launch": {"name": "%1$s", "command": ["jbang", "../../../../agent/Agent.java", "."], "order": 40}}
                    """.formatted(a, llmPort, a.equals("alpha") ? "\"chat.prompt\", " : ""));
        }
        write(dir.resolve("tools/echo/plugin.json"), """
                {"id": "echo", "type": "tool", "version": "1.0.0", "description": "Repeats.", "lifecycle": {"mode": "persistent"},
                 "capabilities": [{"name": "tool.echo", "description": "Repeats.", "triggerEvent": "capability.tool.echo",
                    "inputSchema": {"properties": {"mark": {"type": "string"}}, "required": ["mark"]}}],
                 "subscribes": ["capability.tool.echo", "capability.bid.request"],
                 "launch": {"name": "Echo", "command": ["jbang", "EchoTool.java"], "order": 30}}
                """);
        write(dir.resolve("tools/echo/EchoTool.java"), """
                ///usr/bin/env jbang "$0" "$@" ; exit $?
                //JAVA 26+
                //DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
                //DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
                //SOURCES ../../../../kernel/KernelEvent.java
                //SOURCES ../../../../kernel/Log.java
                //SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
                //SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
                public class EchoTool {
                    public static void main(String[] a) throws Exception {
                        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, (json, out) -> {
                            KernelEvent e = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
                            if ("capability.tool.echo".equals(e.type()))
                                PluginBase.publish(KernelEvent.reply(e, "capability.result", "{\\"result\\":\\"done\\"}", "echo"), out);
                        });
                    }
                }
                """);
    }

    /** ALPHA uses the tool, then asks BETA; BETA uses the tool twice in one round. Each repeats its mission's mark. */
    static HttpServer fakeLlm() throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        s.createContext("/", ex -> {
            byte[] answer;
            try {
                JsonNode messages = KernelEvent.MAPPER.readTree(ex.getRequestBody().readAllBytes()).path("messages");
                String system = "", user = "";
                int round = 0;
                for (JsonNode m : messages) {
                    switch (m.path("role").asText()) {
                        case "system" -> system += m.path("content").toString();
                        case "user" -> { user = m.path("content").toString(); round = 0; }
                        case "assistant" -> round++;
                        default -> { }
                    }
                }
                String mark = lastMark(user);
                Thread.sleep(ThreadLocalRandom.current().nextInt(150, 600));                // missions overlap
                String echo = "{\"mark\":\"" + mark + "\"}", task = "{\"task\":\"do " + mark + "\"}";
                boolean alpha = system.contains("I am ALPHA");
                answer = KernelEvent.MAPPER.writeValueAsBytes(
                        alpha && round == 0 ? completion("tool_echo", echo)
                        : alpha && round == 1 ? completion("agent_beta", task)
                        : !alpha && round == 0 ? completion("tool_echo", echo, "tool_echo", echo)
                        : completion());
            } catch (Exception e) { answer = ("{\"error\":\"" + e + "\"}").getBytes(); }
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, answer.length);
            ex.getResponseBody().write(answer);
            ex.close();
        });
        s.start();
        return s;
    }

    /** A chat completion that calls the tools given (name, arguments, …), or answers "done". */
    static ObjectNode completion(String... tools) {
        ObjectNode r = KernelEvent.MAPPER.createObjectNode().put("id", id()).put("object", "chat.completion").put("created", 1).put("model", "m");
        ObjectNode choice = r.putArray("choices").addObject().put("index", 0).put("finish_reason", tools.length == 0 ? "stop" : "tool_calls");
        ObjectNode msg = choice.putObject("message").put("role", "assistant");
        if (tools.length == 0) msg.put("content", "done");
        else for (int i = 0; i < tools.length; i += 2)
            msg.withArray("tool_calls").addObject().put("id", id()).put("type", "function")
                    .putObject("function").put("name", tools[i]).put("arguments", tools[i + 1]);
        r.putObject("usage").put("prompt_tokens", 3).put("completion_tokens", 2).put("total_tokens", 5);
        return r;
    }

    static String lastMark(String text) {
        String last = null;
        for (Matcher m = MARK.matcher(text == null ? "" : text); m.find(); ) last = m.group();
        return last;
    }

    /** A connection that sees all the traffic, before any interceptor, and asks for the test. */
    static class Observer implements AutoCloseable {
        final String id = "scope-test";
        final SocketChannel ch;
        final OutputStream out;
        final List<KernelEvent> seen = new CopyOnWriteArrayList<>();

        Observer(Path socket) throws Exception {
            ch  = SocketChannel.open(UnixDomainSocketAddress.of(socket));
            out = Channels.newOutputStream(ch);
            InputStream in = Channels.newInputStream(ch);
            send(KernelEvent.of("plugin.register", "{\"id\":\"" + id + "\",\"subscribes\":[],\"observe\":true}", id));
            Thread.ofVirtual().start(() -> {
                try { for (String j; (j = KernelEvent.readFrame(in)) != null; ) seen.add(KernelEvent.MAPPER.readValue(j, KernelEvent.class)); }
                catch (Exception ignored) {}
            });
        }

        synchronized void send(KernelEvent e) throws Exception { KernelEvent.writeFrame(out, KernelEvent.MAPPER.writeValueAsString(e)); }

        boolean live(String... caps) throws Exception {
            String corr = id();
            send(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"system.capability.list\",\"input\":{}}", id, corr, null));
            for (int i = 0; i < 50; i++, Thread.sleep(100))
                for (KernelEvent e : seen)
                    if (corr.equals(e.correlationId()) && "capability.result".equals(e.type())) {
                        Set<String> up = new HashSet<>();
                        for (JsonNode c : KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(e.payload()).path("result").asText("[]")))
                            if (c.path("live").asBoolean()) up.add(c.path("capability").asText());
                        return up.containsAll(List.of(caps));
                    }
            return false;
        }

        /** The missions reported so far, once there are {@code n} or the time is up. */
        List<JsonNode> missions(int n, long timeoutMs) throws Exception {
            long until = System.currentTimeMillis() + timeoutMs;
            while (true) {
                List<JsonNode> all = new ArrayList<>();
                for (KernelEvent e : seen)
                    if (SkillScopeInterceptor.EVT_FINISHED.equals(e.type())) all.add(KernelEvent.MAPPER.readTree(e.payload()));
                if (all.size() >= n || System.currentTimeMillis() > until) return all;
                Thread.sleep(200);
            }
        }

        /** The most missions open at the same time, from the requests and answers seen. */
        int mostAtOnce() {
            Set<String> open = new HashSet<>();
            int most = 0;
            for (KernelEvent e : seen) {
                String mark = lastMark(e.payload());
                if ("chat.prompt".equals(e.type())) open.add("turn:" + e.traceId());
                else if ("chat.response".equals(e.type())) open.remove("turn:" + e.traceId());
                else if ("capability.invoke".equals(e.type()) && mark != null && e.payload().contains("agent.beta")) open.add(e.correlationId());
                else if ("capability.result".equals(e.type())) open.remove(String.valueOf(e.correlationId()));
                most = Math.max(most, open.size());
            }
            return most;
        }

        @Override public void close() throws IOException { ch.close(); }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    static final Map<String, Set<String>> AGENTS = Map.of("assistant", Set.of("chat.respond"), "researcher", Set.of("agent.research"));

    static final class Bus implements KernelBus {
        final List<KernelEvent> routed = new ArrayList<>();
        boolean broken;
        @Override public void sendTo(String pluginId, String json) { throw new AssertionError("it only observes"); }
        @Override public void route(KernelEvent event) { if (broken) throw new IllegalStateException("bus down"); routed.add(event); }
        @Override public void addPendingRoute(String corrId, String sourcePluginId) { throw new AssertionError("it only observes"); }
        @Override public String removePendingRoute(String corrId) { throw new AssertionError("it only observes"); }
    }

    static Bus bus;

    static SkillScopeInterceptor interceptor() {
        bus = new Bus();
        var ix = new SkillScopeInterceptor(bus, null, 60_000);
        ix.configure(AGENTS);
        return ix;
    }

    static KernelEvent invoke(String from, String cap, String corr, String trace) {
        return new KernelEvent(id(), "capability.invoke", "{\"name\":\"" + cap + "\",\"input\":{}}", null, from, corr, null, null, null, trace, null);
    }

    static KernelEvent answer(String type, String from, String corr, String trace) {
        return new KernelEvent(id(), type, "{\"result\":\"x\"}", null, from, corr, null, null, null, trace, null);
    }

    static List<JsonNode> missions() throws Exception {
        List<JsonNode> l = new ArrayList<>();
        for (KernelEvent e : bus.routed) {
            check(e.type().equals("skill.mission.finished") && e.source().equals("kernel"), "" + e);
            l.add(KernelEvent.MAPPER.readTree(e.payload()));
        }
        return l;
    }

    static JsonNode finished(String agent) throws Exception {
        for (JsonNode m : missions()) if (m.path("agent").asText().equals(agent)) return m;
        throw new AssertionError("no mission of " + agent + " ended: " + bus.routed);
    }

    static Map<String, String> calls(JsonNode m) {
        Map<String, String> c = new HashMap<>();
        m.path("calls").forEach(x -> c.put(x.path("correlationId").asText(), x.path("capability").asText()));
        return c;
    }

    static String id() { return UUID.randomUUID().toString(); }

    static Path root() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.isRegularFile(p.resolve("kernel/Kernel.java"))) return p;
        throw new IllegalStateException("run from inside the MK8 repository");
    }

    static void write(Path f, String text) throws IOException { Files.createDirectories(f.getParent()); Files.writeString(f, text); }

    /** Windows lets go of a stopped process's files a moment later: insists for 10 s, then fails (someone still holds them). */
    static void delete(Path dir) throws Exception {
        for (long until = System.currentTimeMillis() + 10_000; Files.exists(dir); Thread.sleep(200)) {
            try (var s = Files.walk(dir)) { for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); return; }
            catch (IOException | UncheckedIOException e) { if (System.currentTimeMillis() > until) throw e; }
        }
    }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}
