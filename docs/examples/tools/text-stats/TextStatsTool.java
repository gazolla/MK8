///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Map;

/** TextStatsTool — tool.text.stats {text}: words, characters and sentences of a text. */
public class TextStatsTool {

    static final String TRIGGER = "capability.tool.text.stats";   // = capabilities[0].triggerEvent
    static final String SOURCE  = "text-stats";                    // = plugin.json "id"

    public static void main(String[] args) throws Exception {
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, TextStatsTool::handle);
    }

    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        if (!TRIGGER.equals(event.type())) return;                 // not for us (PluginBase answers bids)
        try {
            JsonNode input = KernelEvent.MAPPER.readTree(event.payload()).path("input");
            String text = input.path("text").asText("").strip();
            if (text.isEmpty()) throw new IllegalArgumentException("text is required");
            var result = Map.of(
                    "words",      text.split("\s+").length,
                    "characters", text.length(),
                    "sentences",  Arrays.stream(text.split("[.!?]+")).filter(s -> !s.isBlank()).count());
            reply(event, "capability.result", Map.of("result", result), out);
        } catch (Exception e) {
            reply(event, "capability.error", Map.of("reason", String.valueOf(e.getMessage())), out);
        }
    }

    static void reply(KernelEvent origin, String type, Map<String, ?> body, OutputStream out) throws Exception {
        PluginBase.publish(KernelEvent.withCorrelation(type, KernelEvent.MAPPER.writeValueAsString(body),
                SOURCE, origin.correlationId(), origin.sessionId()), out);
    }
}
