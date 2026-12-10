// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * CatalogEntry — one entry per capability declaration found in plugin.json.
 *
 * Shared data record produced by PluginInterceptor and consumed by CapabilityInterceptor
 * via system.catalog.entry events, keeping the two interceptors decoupled.
 * Besides routing/lifecycle data it carries the capability's public contract
 * (pluginType, description, inputSchema, tags, internal, idempotent), so consumers such as
 * agents discover tools through system.capability.list instead of reading other
 * plugins' plugin.json files from disk.
 */
record CatalogEntry(
        String       pluginId,
        String       pluginDir,
        String       capabilityName,
        String       triggerEvent,        // null for agents (no triggerEvent field)
        boolean      onDemand,            // lifecycle.mode == "on-demand"
        boolean      persistent,          // lifecycle.mode == "persistent"
        double       bidWeight,
        int          idleTimeoutSeconds,
        String[]     launchCommand,       // full launch.command array (e.g. ["jbang", "Tool.java"])
        String       pluginType,          // "tool" | "agent" | "system"
        String       description,
        JsonNode     inputSchema,         // null when not declared
        List<String> tags,
        boolean      internal,
        int          idempotentTtlSeconds // > 0 when the capability declared "idempotent": true
) {
    boolean idempotent() { return idempotentTtlSeconds > 0; }
}
