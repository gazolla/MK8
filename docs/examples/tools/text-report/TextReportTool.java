///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/KernelClient.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.OutputStream;
import java.util.Map;

/**
 * TextReportTool — tool.text.report {text}: a one-line report built from two OTHER capabilities
 * (tool.text.stats and tool.datetime.now), found by name through the kernel — never by reading
 * their files or including their code.
 */
public class TextReportTool {

    static final String TRIGGER = "capability.tool.text.report";
    static final String SOURCE  = "text-report";

    public static void main(String[] args) throws Exception {
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, TextReportTool::handle);
    }

    // PluginBase runs each event on its own virtual thread, so blocking calls here are fine.
    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        if (!TRIGGER.equals(event.type())) return;
        try {
            String text = KernelEvent.MAPPER.readTree(event.payload()).path("input").path("text").asText("");
            JsonNode stats = call("tool.text.stats", Map.of("text", text));
            JsonNode now   = call("tool.datetime.now", Map.of("format", "date"));
            String report  = now.asText() + ": " + stats.path("words").asInt() + " words, "
                           + stats.path("sentences").asInt() + " sentences";
            reply(event, "capability.result", Map.of("result", report), out);
        } catch (Exception e) {
            reply(event, "capability.error", Map.of("reason", String.valueOf(e.getMessage())), out);
        }
    }

    /** Invokes a capability and returns its "result", or throws with the provider's reason. */
    static JsonNode call(String capability, Map<String, ?> input) throws Exception {
        KernelClient.Reply r = KernelClient.invoke(capability, input, 30_000);
        if (r == null) throw new IllegalStateException(capability + " did not answer in 30 s");
        JsonNode body = KernelEvent.MAPPER.readTree(r.payload());
        if (!r.ok()) throw new IllegalStateException(capability + " failed: " + body.path("reason").asText(r.payload()));
        return body.path("result");
    }

    static void reply(KernelEvent origin, String type, Map<String, ?> body, OutputStream out) throws Exception {
        PluginBase.publish(KernelEvent.withCorrelation(type, KernelEvent.MAPPER.writeValueAsString(body),
                SOURCE, origin.correlationId(), origin.sessionId()), out);
    }
}
