///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java

import java.io.OutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * UptimePlugin — a persistent system plugin. It listens to a broadcast event (workflow.dag.result),
 * announces itself once connected (uptime.started) and answers one capability,
 * system.uptime.status: since when it runs and how many workflows finished meanwhile.
 */
public class UptimePlugin {

    static final String SOURCE = "uptime";
    static final Instant STARTED = Instant.now();
    static final AtomicLong workflowsDone = new AtomicLong();

    public static void main(String[] args) throws Exception {
        // The 4th argument runs once per connection, right after registration.
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, UptimePlugin::handle, UptimePlugin::connected);
    }

    static void connected(OutputStream out) {
        PluginBase.publishSafe(KernelEvent.of("uptime.started",
                "{\"since\":\"" + STARTED + "\"}", SOURCE), out);
    }

    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        switch (event.type()) {
            case "workflow.dag.result" -> workflowsDone.incrementAndGet();       // broadcast: no reply
            case "capability.system.uptime.status" -> {
                var status = Map.of("since", STARTED.toString(),
                        "uptimeSeconds", Duration.between(STARTED, Instant.now()).toSeconds(),
                        "workflowsDone", workflowsDone.get());
                PluginBase.publish(KernelEvent.withCorrelation("capability.result",
                        KernelEvent.MAPPER.writeValueAsString(Map.of("result", status)),
                        SOURCE, event.correlationId(), event.sessionId()), out);
            }
            default -> { }
        }
    }
}
