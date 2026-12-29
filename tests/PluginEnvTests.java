///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../kernel/Kernel.java
//SOURCES ../launcher/Boot.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * PluginEnvTests — a plugin's process gets the variables it declares and no other, whoever starts
 * it: the boot, or the kernel (on demand and after a crash).
 *
 * Run from anywhere:   jbang tests/PluginEnvTests.java
 */
public class PluginEnvTests {

    interface Body { void run() throws Exception; }
    static int passed = 0, failed = 0;
    static Path dir;
    static final Path ROOT = Files.exists(Path.of("kernel/Kernel.java")) ? Path.of("") : Path.of("..");
    static final Map<String, String> ALL = Map.ofEntries(
            Map.entry("PATH", "/bin"), Map.entry("https_proxy", "http://proxy:3128"), Map.entry("JBANG_CACHE_DIR", "/cache"),
            Map.entry("MK8_SOCKET", "/tmp/x.sock"), Map.entry("MK8_WORKSPACE_DIR", "/ws"),
            Map.entry("MK8_TOOLS_TOKEN", "t1"), Map.entry("MK8_AUDIT_SIGNING_KEY", "t2"), Map.entry("MK8_DEMO_FILE", "f"),
            Map.entry("GROQ_API_KEY", "k1"), Map.entry("NVIDIA_API_KEY", "k2"), Map.entry("NOTES_TOKEN", "n"));

    public static void main(String[] args) throws Exception {
        dir = Files.createTempDirectory("mk8-env-");
        run("undeclared MK8_* variables, secret or not, are not given",  PluginEnvTests::undeclared);
        run("declared ones are: envFrom, secrets, llm",                  PluginEnvTests::declared);
        run("the default agent key comes from PluginConfig",             PluginEnvTests::defaultKey);
        run("MK8_ENV_GRANT gives one plugin, or all, a variable",        PluginEnvTests::grant);
        run("an unreadable plugin.json gets the common variables only",  PluginEnvTests::brokenManifest);
        run("the log names what the code uses and was not given",        PluginEnvTests::warning);
        run("--inherit-env gives everything",                            PluginEnvTests::inherit);
        run("the boot starts a process with the same variables as the kernel", PluginEnvTests::bootAndKernel);
        run("the kernel itself still gets everything",                   PluginEnvTests::kernelProcess);
        run("plugin-env.json has every variable the platform's code reads in a plugin, and an isolated instance's", PluginEnvTests::platformList);
        run("boot control channel validates token, refuses invalid/corrupt, enforces rapid-restart guard and least-privilege env", PluginEnvTests::bootControlChannel);
        try (var s = Files.walk(dir)) { for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }

    static void undeclared() throws Exception {
        var env = kernel(plugin("a", "{\"id\":\"a\",\"type\":\"tool\"}"), ALL);
        check(env.keySet().equals(Set.of("PATH", "https_proxy", "JBANG_CACHE_DIR", "MK8_SOCKET", "MK8_WORKSPACE_DIR")), env.keySet());
    }

    static void declared() throws Exception {
        var env = kernel(plugin("b", """
                {"id":"b","type":"agent","envFrom":["MK8_DEMO_FILE"],"secrets":[{"key":"MK8_TOOLS_TOKEN"}],"llm":{"provider":"groq"}}"""), ALL);
        check(env.containsKey("MK8_DEMO_FILE") && env.containsKey("MK8_TOOLS_TOKEN") && env.containsKey("GROQ_API_KEY")
                && !env.containsKey("NVIDIA_API_KEY") && !env.containsKey("MK8_AUDIT_SIGNING_KEY"), env.keySet());
    }

    static void defaultKey() throws Exception {
        Path d = plugin("c", "{\"id\":\"c\",\"type\":\"agent\"}");
        String key = new PluginConfig(KernelEvent.MAPPER.createObjectNode()).llmApiKeyEnv();
        check(kernel(d, ALL).containsKey(key), "no " + key);
    }

    static void grant() throws Exception {
        Map<String, String> all = new HashMap<>(ALL);
        all.put("MK8_ENV_GRANT", "mcp:NOTES_TOKEN, *:MK8_DEMO_FILE, :X, mcp:");
        var mcp = kernel(plugin("mcp", "{\"id\":\"mcp\"}"), all);
        var other = kernel(plugin("other", "{\"id\":\"other\"}"), all);
        check(mcp.containsKey("NOTES_TOKEN") && mcp.containsKey("MK8_DEMO_FILE"), mcp.keySet());
        check(!other.containsKey("NOTES_TOKEN") && other.containsKey("MK8_DEMO_FILE") && !other.containsKey("MK8_ENV_GRANT"), other.keySet());
    }

    static void brokenManifest() throws Exception {
        var env = kernel(plugin("broken", "{ not json"), ALL);
        check(env.containsKey("PATH") && !env.containsKey("MK8_TOOLS_TOKEN"), env.keySet());
    }

    static void warning() throws Exception {
        Path d = plugin("w", "{\"id\":\"w\"}");
        Files.writeString(d.resolve("W.java"), "class W { String t = System.getenv(\"NOTES_TOKEN\"), p = System.getenv(\"PATH\"), n = System.getenv(\"NOT_SET\"), s = \"_\", e = \"ERROR\"; }");
        Map<String, String> all = new HashMap<>(ALL);
        all.put("_", "/usr/bin/env");
        all.put("ERROR", "1");
        String line = PluginEnv.warning(d, all, kernel(d, all));
        check(line != null && line.contains("NOTES_TOKEN") && !line.contains("PATH") && !line.contains("NOT_SET") && !line.contains("ERROR"), line);
        check(PluginEnv.warning(plugin("q", "{\"id\":\"q\"}"), ALL, Map.of()) == null, "a plugin with nothing missing was told off");
    }

    static void inherit() throws Exception {
        check(PluginEnv.of(plugin("i", "{\"id\":\"i\"}"), ALL, true, null).equals(ALL), "not everything");
    }

    static void bootAndKernel() throws Exception {
        Path d = plugin("same", "{\"id\":\"same\",\"envFrom\":[\"MK8_DEMO_FILE\"]}");
        Boot.dotEnv = ALL_BUT_PATH();
        Set<String> started = started(d, d);
        Map<String, String> parent = new HashMap<>(System.getenv());
        parent.putAll(Boot.dotEnv);
        Set<String> kernel = PluginInterceptor.buildPluginEnv(d, parent, false, dir.toString()).keySet();
        check(started.equals(kernel), "boot " + started + "\nkernel " + kernel);
        check(started.contains("MK8_DEMO_FILE") && !started.contains("MK8_TOOLS_TOKEN") && !started.contains("NVIDIA_API_KEY"), started);
    }

    static void kernelProcess() throws Exception {
        Boot.dotEnv = ALL_BUT_PATH();
        Set<String> started = started(plugin("k", "{\"id\":\"k\"}"), null);
        check(started.containsAll(Boot.dotEnv.keySet()), started);
    }

    static void platformList() throws Exception {
        Set<String> list = new HashSet<>(), read = new TreeSet<>();
        for (JsonNode names : KernelEvent.MAPPER.readTree(ROOT.resolve("kernel/interceptors/plugin/plugin-env.json").toFile()))
            names.forEach(n -> list.add(n.asText()));
        List<Path> files = new ArrayList<>(List.of(ROOT.resolve("kernel/KernelSocket.java")));
        for (String d : List.of("agent", "launcher/template/helpers"))
            try (var s = Files.list(ROOT.resolve(d))) { files.addAll(s.filter(p -> p.toString().endsWith(".java")).toList()); }
        for (Path f : files) {
            Matcher m = Pattern.compile("\"(MK8_[A-Z0-9_]+)\"").matcher(Files.readString(f));
            while (m.find()) read.add(m.group(1));
        }
        read.addAll(Boot.INSTANCE_VARS);      // where an isolated instance keeps its data: never lost for want of a declaration
        read.removeAll(list);
        check(read.isEmpty(), "not in plugin-env.json: " + read);
    }

    static void bootControlChannel() throws Exception {
        String tok = Boot.newToken();
        check(tok != null && tok.length() == 64, "token length");
        Path ctrl = Boot.controlFile(dir.resolve("test.sock"));
        check(ctrl.getFileName().toString().equals("test.sock.ctrl"), ctrl);

        // Missing file → null
        check(Boot.readControlRequest(ctrl, tok) == null, "missing ctrl");

        // Valid restart request → accepted and file consumed
        Files.writeString(ctrl, "{\"action\":\"restart\",\"token\":\"" + tok + "\",\"source\":\"platform\",\"sessionId\":\"console-local\"}");
        Boot.ControlRequest req = Boot.readControlRequest(ctrl, tok);
        check(req != null && "restart".equals(req.action()) && "platform".equals(req.source()), req);
        check(!Files.exists(ctrl), "ctrl file should be consumed");

        // Valid stop request → accepted
        Files.writeString(ctrl, "{\"action\":\"stop\",\"token\":\"" + tok + "\",\"source\":\"platform\"}");
        Boot.ControlRequest stopReq = Boot.readControlRequest(ctrl, tok);
        check(stopReq != null && "stop".equals(stopReq.action()), stopReq);

        // Wrong token → refused (fail-closed) and consumed
        Files.writeString(ctrl, "{\"action\":\"restart\",\"token\":\"wrong\",\"source\":\"evil\"}");
        check(Boot.readControlRequest(ctrl, tok) == null && !Files.exists(ctrl), "wrong token refused");

        // Blank expected token → refused (fail-closed)
        Files.writeString(ctrl, "{\"action\":\"restart\",\"token\":\"" + tok + "\"}");
        check(Boot.readControlRequest(ctrl, "") == null && !Files.exists(ctrl), "blank expected token refused");

        // Unknown action → refused
        Files.writeString(ctrl, "{\"action\":\"rm\",\"token\":\"" + tok + "\"}");
        check(Boot.readControlRequest(ctrl, tok) == null, "unknown action refused");

        // Corrupt JSON → refused
        Files.writeString(ctrl, "{not-json");
        check(Boot.readControlRequest(ctrl, tok) == null && !Files.exists(ctrl), "corrupt json refused");

        // Rapid-restart guard: allows 3 in window, refuses 4th, allows again after window
        Deque<Long> hist = new ArrayDeque<>();
        check(Boot.allowRestart(hist, 1000, 3, 60_000), "r1");
        check(Boot.allowRestart(hist, 2000, 3, 60_000), "r2");
        check(Boot.allowRestart(hist, 3000, 3, 60_000), "r3");
        check(!Boot.allowRestart(hist, 4000, 3, 60_000), "r4 blocked");
        check(Boot.allowRestart(hist, 62_000, 3, 60_000), "r5 allowed after window");

        // Least-privilege: MK8_CONTROL_TOKEN only reaches a plugin declaring it in envFrom
        Boot.controlToken = tok;
        Boot.controlPath = ctrl;
        try {
            Path unauth = plugin("no-ctrl", "{\"id\":\"no-ctrl\"}");
            Path auth = plugin("with-ctrl", "{\"id\":\"with-ctrl\",\"envFrom\":[\"MK8_CONTROL_TOKEN\",\"MK8_CONTROL_FILE\"]}");
            Set<String> unauthEnv = started(unauth, unauth);
            Set<String> authEnv = started(auth, auth);
            check(!unauthEnv.contains("MK8_CONTROL_TOKEN"), "undeclared plugin got MK8_CONTROL_TOKEN");
            check(authEnv.contains("MK8_CONTROL_TOKEN") && authEnv.contains("MK8_CONTROL_FILE"), "declared plugin missed control vars");
        } finally {
            Boot.controlToken = null;
            Boot.controlPath = null;
        }
    }

    static Map<String, String> ALL_BUT_PATH() { Map<String, String> m = new HashMap<>(ALL); m.remove("PATH"); return m; }

    static Map<String, String> kernel(Path plugin, Map<String, String> all) { return PluginInterceptor.buildPluginEnv(plugin, all, false, null); }

    /** The variables a process started by the boot really has. */
    static Set<String> started(Path workDir, Path pluginDir) throws Exception {
        Files.writeString(workDir.resolve("Dump.java"), "public class Dump { public static void main(String[] a) throws Exception { "
                + "java.nio.file.Files.write(java.nio.file.Path.of(\"env.txt\"), System.getenv().keySet()); } }");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process p = Boot.spawn("dump", pluginDir, workDir.toFile(), dir.toFile(), false, java, "Dump.java");
        check(p.waitFor() == 0, "the process failed: " + Files.readString(dir.resolve("dump.log")));
        return new TreeSet<>(Files.readAllLines(workDir.resolve("env.txt")));
    }

    static Path plugin(String id, String manifest) throws Exception {
        Path d = Files.createDirectories(dir.resolve(id));
        Files.writeString(d.resolve("plugin.json"), manifest);
        return d;
    }

    static void check(boolean ok, Object got) { if (!ok) throw new AssertionError(String.valueOf(got)); }

    static void run(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + ": " + t); }
    }
}
