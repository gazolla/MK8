///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/system/mcp/McpBridge.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * McpTests — the MCP bridge (system/mcp) against a fake MCP server (tests/fixtures/FakeMcpServer.java,
 * started with plain `java`, so no network or npm is needed).
 *
 * Run from the repository root:   jbang tests/McpTests.java
 */
public class McpTests {

    static int passed = 0, failed = 0;
    static final Path ROOT = Path.of(System.getProperty("user.dir"));
    static final String FAKE = ROOT.resolve("tests/fixtures/FakeMcpServer.java").toString().replace('\\', '/');

    public static void main(String[] args) throws Exception {
        test("client: handshake, paginated tools/list, tools/call",    McpTests::clientBasics);
        test("client: the server gets a minimal environment",          McpTests::clientEnvironment);
        test("client: server ping answered, errors surfaced",          McpTests::clientPingAndErrors);
        test("bridge: tools registered as mcp.<server>.<tool> with contract", McpTests::bridgeRegisters);
        test("bridge: an invoke becomes tools/call; isError → error",  McpTests::bridgeCalls);
        test("bridge: tools allow-list and bad server names",         McpTests::bridgeAllowList);
        test("bridge: a server that exits is unregistered and restarted", McpTests::bridgeRestarts);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static McpClient fake(Map<String, String> env) throws Exception {
        return McpClient.start("fake", List.of("java", FAKE), env, null, 30_000);
    }

    static void clientBasics() throws Exception {
        try (var c = fake(Map.of())) {
            var tools = c.listTools(10_000);
            check(tools.stream().map(McpClient.Tool::name).toList().equals(List.of("echo", "fail", "env", "pinged", "Crash Now")),
                    "both pages listed: " + tools);
            check(tools.get(0).inputSchema().path("required").get(0).asText().equals("text"), "schema kept");
            JsonNode r = c.callTool("echo", KernelEvent.MAPPER.readTree("{\"text\":\"oi\"}"), 10_000);
            check(McpBridge.text(r).equals("echo: oi") && !r.path("isError").asBoolean(), "echo: " + r);
        }
    }

    static void clientEnvironment() throws Exception {
        String outside = System.getenv("USERNAME") != null ? "USERNAME" : "USER";
        try (var c = fake(Map.of("ALLOWED_X", "1"))) {
            check(env(c, "ALLOWED_X").equals("ALLOWED_X=set"), "configured env passed");
            check(env(c, outside).equals(outside + "=unset"), "other variables are not inherited");
            check(env(c, "MK8_SOCKET").equals("MK8_SOCKET=unset"), "no kernel socket");
            check(env(c, "PATH").equals("PATH=set") || env(c, "Path").equals("Path=set"), "PATH kept so programs start");
        }
    }

    static String env(McpClient c, String name) throws Exception {
        return McpBridge.text(c.callTool("env", KernelEvent.MAPPER.createObjectNode().put("name", name), 10_000));
    }

    static void clientPingAndErrors() throws Exception {
        try (var c = fake(Map.of())) {
            Thread.sleep(300);
            check(McpBridge.text(c.callTool("pinged", null, 10_000)).equals("pinged=true"), "the server's ping got a result");
            check(c.callTool("fail", null, 10_000).path("isError").asBoolean(), "isError kept");
            try { c.callTool("nope", null, 10_000); check(false, "unknown tool must throw"); }
            catch (McpClient.McpError e) { check(e.getMessage().contains("unknown tool"), "JSON-RPC error surfaced: " + e.getMessage()); }
            c.callTool("Crash Now", null, 2_000);
            check(false, "a crashed server must fail the pending call");
        } catch (McpClient.McpError e) {
            check(e.getMessage().contains("exited") || e.getMessage().contains("timed out"), "pending call failed: " + e.getMessage());
        }
    }

    // ── Bridge ────────────────────────────────────────────────────────────────

    static ByteArrayOutputStream bridge(String serversJson) throws Exception {
        Path cfg = Files.createTempDirectory("mk8mcp").resolve("mcp.json");
        Files.writeString(cfg, "{\"mcpServers\":" + serversJson + "}");
        var old = new ArrayList<>(McpBridge.servers.values());
        McpBridge.loadServers(cfg);                       // marks the previous servers removed
        old.forEach(s -> { if (s.client != null) s.client.close(); });
        McpBridge.byCapability.clear();
        var out = new ByteArrayOutputStream();
        McpBridge.connected(out);
        long deadline = System.currentTimeMillis() + 30_000;
        while (McpBridge.servers.values().stream().anyMatch(s -> s.state.equals("starting")) && System.currentTimeMillis() < deadline)
            Thread.sleep(100);
        return out;
    }

    static String server(String extra) {
        return "{\"command\":\"java\",\"args\":[\"" + FAKE + "\"]" + extra + "}";
    }

    static void bridgeRegisters() throws Exception {
        var out = bridge("{\"fake\":" + server(",\"tags\":[\"demo\"]") + "}");
        List<JsonNode> regs = events(out, "capability.register");
        check(regs.size() == 5, "five tools registered: " + regs.size());
        JsonNode echo = regs.stream().filter(r -> r.path("name").asText().equals("mcp.fake.echo")).findFirst().orElseThrow();
        check(echo.path("type").asText().equals("tool") && echo.path("pluginId").asText().equals("mcp"), "type tool, provider mcp: " + echo);
        check(echo.path("description").asText().equals("[MCP fake] Echoes the text back"), "description: " + echo);
        check(echo.path("inputSchema").path("properties").has("text"), "schema: " + echo);
        check(echo.path("tags").toString().equals("[\"mcp\",\"mcp-fake\",\"demo\"]"), "tags: " + echo);
        check(!echo.has("triggerEvent"), "no trigger: invokes arrive as message.mcp");
        check(regs.stream().anyMatch(r -> r.path("name").asText().equals("mcp.fake.crash_now")), "names sanitized");
        check(!events(out, "system.catalog.refresh").isEmpty(), "catalog refresh requested");
        JsonNode status = KernelEvent.MAPPER.valueToTree(McpBridge.status());
        check(status.get(0).path("state").asText().equals("running") && status.get(0).path("capabilities").size() == 5, "status: " + status);
        check(McpBridge.capabilityName("x", "a".repeat(80)) == null, "over-long names refused");
    }

    static void bridgeCalls() throws Exception {
        bridge("{\"fake\":" + server("") + "}");
        JsonNode ok = invoke("mcp.fake.echo", "{\"text\":\"ola\"}");
        check(ok.path("type").asText().equals("capability.result")
                && KernelEvent.MAPPER.readTree(ok.path("payload").asText()).path("result").asText().equals("echo: ola"), "result: " + ok);
        check(ok.path("correlationId").asText().equals("c1"), "reply correlated");
        JsonNode err = invoke("mcp.fake.fail", "{}");
        check(err.path("type").asText().equals("capability.error") && err.path("payload").asText().contains("boom"), "isError → error: " + err);
        JsonNode none = invoke("mcp.other.tool", "{}");
        check(none.path("type").asText().equals("capability.error") && none.path("payload").asText().contains("not available"), "unknown: " + none);
    }

    static void bridgeAllowList() throws Exception {
        var out = bridge("{\"fake\":" + server(",\"tools\":[\"echo\"]") + ",\"Bad Name\":" + server("") + "}");
        List<JsonNode> regs = events(out, "capability.register");
        check(regs.size() == 1 && regs.get(0).path("name").asText().equals("mcp.fake.echo"), "only the listed tool: " + regs);
        check(!McpBridge.servers.containsKey("Bad Name"), "invalid server name skipped");
    }

    static void bridgeRestarts() throws Exception {
        McpBridge.maxRestarts = 1;
        var out = bridge("{\"fake\":" + server("") + "}");
        var s = McpBridge.servers.get("fake");
        var first = s.client;
        Thread.sleep(500);                                // the previous test's server finishes leaving
        int unreg0 = events(out, "capability.unregister").size(), reg0 = events(out, "capability.register").size();
        invoke("mcp.fake.crash_now", "{}");
        long deadline = System.currentTimeMillis() + 20_000;
        while ((s.client == null || s.client == first || !s.state.equals("running")) && System.currentTimeMillis() < deadline)
            Thread.sleep(200);
        check(events(out, "capability.unregister").size() - unreg0 == 5, "all five unregistered on exit: " + events(out, "capability.unregister").size() + " " + s.state + " " + s.error);
        check(s.client != null && s.client != first && s.state.equals("running"), "restarted: " + s.state + " " + s.error);
        check(events(out, "capability.register").size() - reg0 == 5, "registered again after the restart: " + events(out, "capability.register").size());
        JsonNode ok = invoke("mcp.fake.echo", "{\"text\":\"de volta\"}");
        check(ok.path("type").asText().equals("capability.result"), "works after the restart: " + ok);
        s.client.close();
    }

    static JsonNode invoke(String cap, String input) throws Exception {
        var out = new ByteArrayOutputStream();
        // The bridge logs what a server prints on the same connection, at any time: also before the answer.
        KernelEvent.writeFrame(out, KernelEvent.MAPPER.writeValueAsString(KernelEvent.of("log.info", "{}", "mcp")));
        McpBridge.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("message.mcp",
                "{\"name\":\"" + cap + "\",\"input\":" + input + "}", "assistant", "c1", "s1")), out);
        var in = new ByteArrayInputStream(out.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (Set.of("capability.result", "capability.error").contains(e.path("type").asText())) return e;
        }
        return KernelEvent.MAPPER.createObjectNode();
    }

    static List<JsonNode> events(ByteArrayOutputStream out, String type) throws Exception {
        var list = new ArrayList<JsonNode>();
        var in = new ByteArrayInputStream(out.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().equals(type)) list.add(KernelEvent.MAPPER.readTree(e.path("payload").asText()));
        }
        return list;
    }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
