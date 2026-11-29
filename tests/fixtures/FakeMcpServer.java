import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FakeMcpServer — a tiny MCP server over stdio for the tests (JDK only: java FakeMcpServer.java).
 * Tools: echo {text}, fail (isError), env {name} (is that variable set?), pinged (did the client
 * answer our ping?), crash (exits). tools/list is paginated (two pages) to test cursors.
 */
public class FakeMcpServer {
    static volatile boolean pingAnswered = false;

    public static void main(String[] a) throws Exception {
        var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        System.err.println("fake server up");
        for (String line; (line = in.readLine()) != null; ) {
            if (line.contains("\"id\":\"srv-ping\"")) { pingAnswered = line.contains("\"result\""); continue; }
            String method = find(line, "\"method\":\"([^\"]+)\"");
            String id = find(line, "\"id\":(\\d+)");
            if (method == null) continue;
            switch (method) {
                case "initialize" -> send(id, "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"fake\",\"version\":\"1\"}}");
                case "notifications/initialized" ->
                        System.out.println("{\"jsonrpc\":\"2.0\",\"id\":\"srv-ping\",\"method\":\"ping\"}");
                case "tools/list" -> {
                    if (!line.contains("\"cursor\":\"p2\""))
                        send(id, "{\"tools\":[" + tool("echo", "Echoes the text back", "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\",\"description\":\"what to echo\"}},\"required\":[\"text\"]}")
                                + "," + tool("fail", "Always fails", "{\"type\":\"object\"}") + "],\"nextCursor\":\"p2\"}");
                    else
                        send(id, "{\"tools\":[" + tool("env", "Is a variable set", "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}}}")
                                + "," + tool("pinged", "Did the client answer ping", "{\"type\":\"object\"}")
                                + "," + tool("Crash Now", "Exits the server", "{\"type\":\"object\"}") + "]}");
                }
                case "tools/call" -> {
                    String name = find(line, "\"params\":\\{\"name\":\"([^\"]+)\"");
                    switch (name == null ? "" : name) {
                        case "echo" -> send(id, content("echo: " + find(line, "\"text\":\"([^\"]*)\""), false));
                        case "fail" -> send(id, content("boom", true));
                        case "env" -> {
                            String var = find(line, "\"name\":\"([^\"]*)\"\\}");
                            send(id, content(var + "=" + (System.getenv(var) != null ? "set" : "unset"), false));
                        }
                        case "pinged" -> send(id, content("pinged=" + pingAnswered, false));
                        case "Crash Now" -> System.exit(3);
                        default -> System.out.println("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"error\":{\"code\":-32602,\"message\":\"unknown tool\"}}");
                    }
                }
                default -> { if (id != null) System.out.println("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"error\":{\"code\":-32601,\"message\":\"no\"}}"); }
            }
            System.out.flush();
        }
    }

    static String tool(String name, String desc, String schema) {
        return "{\"name\":\"" + name + "\",\"description\":\"" + desc + "\",\"inputSchema\":" + schema + "}";
    }

    static String content(String text, boolean error) {
        return "{\"content\":[{\"type\":\"text\",\"text\":\"" + text + "\"}],\"isError\":" + error + "}";
    }

    static void send(String id, String result) {
        System.out.println("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}");
        System.out.flush();
    }

    static String find(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m.group(1) : null;
    }
}
