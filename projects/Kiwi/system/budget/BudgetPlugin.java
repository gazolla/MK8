///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/Log.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/Workspace.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.*;

/**
 * BudgetPlugin — daily limits and capability allow-lists per subject (a plugin id, e.g. the
 * steward). It does not know who its subjects are: policies live in plugin.json ("budget.policies"),
 * and a subject without a policy is unlimited.
 *
 *   budget.authorize {subject, spend:{resource:n}, capabilities?:[...]}
 *       → {allowed:true, remaining:{...}}   — and the spend is recorded, atomically
 *       → {allowed:false, reason}           — nothing is recorded
 *   budget.status {subject?}                → today's usage, limits and allowed capabilities
 *
 * Callers that gate an action (the workflow engine before a DAG, the heartbeat before a cycle)
 * call authorize themselves, so the limit holds whatever an LLM decides. Usage is kept per local
 * day in data/budget.json (MK8_BUDGET_FILE) and survives restarts.
 */
public class BudgetPlugin {

    static final String SOURCE_ID = "budget";
    static final Object LOCK = new Object();

    record Policy(Map<String, Integer> daily, List<String> capabilities) {
        boolean allows(String capability) {
            if (capabilities == null) return true;                     // no list → any capability
            for (String p : capabilities)
                if (p.endsWith("*") ? capability.startsWith(p.substring(0, p.length() - 1)) : p.equals(capability))
                    return true;
            return false;
        }
    }

    // Set from plugin.json at start; tests set them directly.
    static volatile Map<String, Policy> policies = Map.of();
    static volatile Path stateFile = stateFileDefault();
    static volatile java.util.function.Supplier<LocalDate> today = LocalDate::now;

    public static void main(String[] args) throws Exception {
        KernelEvent.initLogging();
        configure(KernelEvent.MAPPER.readTree(Path.of("plugin.json").toFile()).path("budget"));
        Log.rawInfo("[BUDGET] Starting. Policies for " + policies.keySet() + ", state " + stateFile);
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, BudgetPlugin::handle);
    }

    static Path stateFileDefault() {
        String env = System.getenv("MK8_BUDGET_FILE");
        return env != null && !env.isBlank() ? Path.of(env) : Workspace.PROJECT_ROOT.resolve("data/budget.json");
    }

    static void configure(JsonNode cfg) {
        Map<String, Policy> p = new HashMap<>();
        cfg.path("policies").fields().forEachRemaining(e -> {
            Map<String, Integer> daily = new HashMap<>();
            e.getValue().path("daily").fields().forEachRemaining(d -> daily.put(d.getKey(), d.getValue().asInt()));
            List<String> caps = null;
            if (e.getValue().has("capabilities")) {
                caps = new ArrayList<>();
                for (JsonNode c : e.getValue().get("capabilities")) caps.add(c.asText());
            }
            p.put(e.getKey(), new Policy(Map.copyOf(daily), caps == null ? null : List.copyOf(caps)));
        });
        policies = Map.copyOf(p);
    }

    static void handle(String json, OutputStream out) throws Exception {
        Log.configure(SOURCE_ID, out);
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        try {
            Object result = switch (event.type()) {
                case "capability.budget.authorize" -> authorize(input(event));
                case "capability.budget.status"    -> status(input(event).path("subject").asText(null));
                default -> null;
            };
            if (result != null) reply("capability.result", event, Map.of("result", result), out);
        } catch (IllegalArgumentException e) {
            reply("capability.error", event, Map.of("reason", e.getMessage()), out);
        }
    }

    // ── Capabilities ──────────────────────────────────────────────────────────

    static Map<String, Object> authorize(JsonNode in) throws Exception {
        String subject = in.path("subject").asText("").strip();
        if (subject.isEmpty()) throw new IllegalArgumentException("subject is required");
        Policy policy = policies.get(subject);
        if (policy == null) return Map.of("allowed", true, "unlimited", true);

        for (JsonNode c : in.path("capabilities")) {
            if (!policy.allows(c.asText()))
                return deny(subject, "capability " + c.asText() + " is not allowed for " + subject
                        + " (allowed: " + policy.capabilities() + ")");
        }
        synchronized (LOCK) {
            ObjectNode state = load();
            ObjectNode used = usedBy(state, subject);
            Map<String, Integer> remaining = new LinkedHashMap<>();
            var spend = in.path("spend").fields();
            List<Map.Entry<String, JsonNode>> items = new ArrayList<>();
            spend.forEachRemaining(items::add);
            for (var item : items) {
                Integer limit = policy.daily().get(item.getKey());
                if (limit == null) continue;                            // resource not limited
                int after = used.path(item.getKey()).asInt(0) + Math.max(0, item.getValue().asInt(0));
                if (after > limit)
                    return deny(subject, "daily " + item.getKey() + " limit reached for " + subject + " ("
                            + used.path(item.getKey()).asInt(0) + "/" + limit + " used today, "
                            + item.getValue().asInt() + " more requested)");
                remaining.put(item.getKey(), limit - after);
            }
            for (var item : items)
                used.put(item.getKey(), used.path(item.getKey()).asInt(0) + Math.max(0, item.getValue().asInt(0)));
            save(state);
            Log.rawInfo("[BUDGET] " + subject + " spent " + items.stream().map(i -> i.getKey() + "=" + i.getValue()).toList()
                    + " remaining " + remaining);
            return Map.of("allowed", true, "remaining", remaining);
        }
    }

    static Map<String, Object> status(String subject) throws Exception {
        synchronized (LOCK) {
            ObjectNode state = load();
            Map<String, Object> subjects = new LinkedHashMap<>();
            for (var e : new TreeMap<>(policies).entrySet()) {
                if (subject != null && !subject.isBlank() && !subject.equals(e.getKey())) continue;
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("daily", e.getValue().daily());
                s.put("usedToday", state.path("used").path(e.getKey()));
                s.put("capabilities", e.getValue().capabilities() == null ? "any" : e.getValue().capabilities());
                subjects.put(e.getKey(), s);
            }
            return Map.of("date", state.path("date").asText(), "subjects", subjects,
                    "note", "subjects not listed are unlimited");
        }
    }

    static Map<String, Object> deny(String subject, String reason) {
        Log.rawInfo("[BUDGET] denied " + subject + ": " + reason);
        return Map.of("allowed", false, "reason", reason);
    }

    // ── State (one file, reset each local day) ────────────────────────────────

    static ObjectNode load() throws Exception {
        String day = today.get().toString();
        if (Files.exists(stateFile)) {
            JsonNode s = KernelEvent.MAPPER.readTree(stateFile.toFile());
            if (s instanceof ObjectNode o && day.equals(o.path("date").asText())) return o;
        }
        ObjectNode fresh = KernelEvent.MAPPER.createObjectNode();
        fresh.put("date", day);
        fresh.putObject("used");
        return fresh;
    }

    static ObjectNode usedBy(ObjectNode state, String subject) {
        ObjectNode used = (ObjectNode) state.get("used");
        return used.has(subject) ? (ObjectNode) used.get(subject) : used.putObject(subject);
    }

    static void save(ObjectNode state) throws Exception {
        Files.createDirectories(stateFile.toAbsolutePath().getParent());
        Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
        Files.writeString(tmp, state.toPrettyString());
        Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static JsonNode input(KernelEvent e) throws Exception {
        JsonNode p = KernelEvent.MAPPER.readTree(e.payload());
        return p.has("input") ? p.get("input") : p;
    }

    static void reply(String type, KernelEvent origin, Object payload, OutputStream out) throws Exception {
        PluginBase.publish(KernelEvent.withCorrelation(type, KernelEvent.MAPPER.writeValueAsString(payload),
                SOURCE_ID, origin.correlationId(), origin.sessionId()), out);
    }
}
