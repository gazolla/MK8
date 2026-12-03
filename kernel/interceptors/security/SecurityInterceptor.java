// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SecurityInterceptor — Pluggable generic capability access-control interceptor (zero domain coupling).
 *
 * Activated when included in Kernel's interceptor args (e.g. projects/Kiwi/Boot.java).
 * Enforces declarative metadata declared in plugin.json capabilities & manifests using the
 * Kernel-authenticated {@code event.source()}:
 *   - "deniedCallers":      [pluginId...]  — explicitly refused callers
 *   - "allowedCallers":     [pluginId...]  — allow-list of callers (supports trailing '*' prefix)
 *   - "allowedCallerTypes": [pluginType...] — allow-list of caller types ("system", "agent", "tool")
 *   - "internal":           true           — refused for known "agent" callers with seeInternalTools=false
 *   - caller "toolTags":    [...]          — if an "agent" declares non-empty toolTags and target cap has tags,
 *                                            requires overlap (excluding system.capability.* built-ins)
 */
class SecurityInterceptor implements EventInterceptor, InterceptorLifecycle {

    private static final String EVT_INVOKE        = "capability.invoke";
    private static final String EVT_ERROR         = "capability.error";
    private static final String EVT_CATALOG_ENTRY = "system.catalog.entry";
    private static final String EVT_CATALOG_READY = "system.catalog.ready";
    private static final Set<String> DEFAULT_SCAN_EXCLUDE = Set.of("workspace", "data", "logs", "scratch");

    record CapPolicy(
            String providerType,
            boolean internal,
            Set<String> tags,
            List<String> allowedCallers,
            List<String> allowedCallerTypes,
            List<String> deniedCallers
    ) {}

    record CallerProfile(
            String pluginType,
            boolean seeInternalTools,
            Set<String> toolTags
    ) {}

    private final KernelBus bus;
    private final Path scanRoot;
    private final Set<String> scanExclude;
    private volatile Map<String, CapPolicy>     capPolicies    = Map.of();
    private volatile Map<String, CallerProfile> callerProfiles = Map.of();
    private final Map<String, CapPolicy>        runtimeCaps    = new ConcurrentHashMap<>();

    SecurityInterceptor(KernelBus bus) {
        this(bus, null);
    }

    SecurityInterceptor(KernelBus bus, KernelConfig config) {
        this.bus         = bus;
        this.scanRoot    = config != null ? config.scanRoot() : null;
        this.scanExclude = config != null ? config.scanExclude() : Set.of();
    }

    @Override
    public void onStart() {
        reloadFromDisk();
    }

    @Override public Set<String> publishes()  { return Set.of(EVT_ERROR); }
    @Override public Set<String> subscribes() { return Set.of(EVT_INVOKE, EVT_CATALOG_ENTRY, EVT_CATALOG_READY); }

    @Override
    public boolean handles(String type) {
        return EVT_INVOKE.equals(type) || EVT_CATALOG_ENTRY.equals(type) || EVT_CATALOG_READY.equals(type);
    }

    @Override
    public boolean intercept(KernelEvent event, String json) throws Exception {
        return switch (event.type()) {
            case EVT_CATALOG_ENTRY -> { stageCatalogEntry(event); yield false; }
            case EVT_CATALOG_READY -> { reloadFromDisk(); yield false; }
            case EVT_INVOKE        -> enforceInvoke(event);
            default                -> false;
        };
    }

    private void stageCatalogEntry(KernelEvent event) {
        try {
            JsonNode p = KernelEvent.MAPPER.readTree(event.payload());
            String cap = p.path("capabilityName").asText("");
            if (cap.isBlank()) return;
            runtimeCaps.put(cap, new CapPolicy(
                    p.path("pluginType").asText(""),
                    p.path("internal").asBoolean(false),
                    readSet(p.path("tags")),
                    readList(p.path("allowedCallers")),
                    readList(p.path("allowedCallerTypes")),
                    readList(p.path("deniedCallers"))));
        } catch (Exception ignored) {}
    }

    void reloadFromDisk() {
        if (scanRoot == null || !Files.isDirectory(scanRoot)) return;
        Map<String, CapPolicy> caps = new HashMap<>();
        Map<String, CallerProfile> callers = new HashMap<>();
        try {
            Path kernelDir = scanRoot.resolve("kernel");
            Files.walkFileTree(scanRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes a) {
                    if (dir.equals(scanRoot)) return FileVisitResult.CONTINUE;
                    String name = dir.getFileName().toString();
                    boolean skip = dir.equals(kernelDir) || name.startsWith(".") || name.startsWith("_")
                            || DEFAULT_SCAN_EXCLUDE.contains(name) || scanExclude.contains(name);
                    return skip ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes a) {
                    if ("plugin.json".equals(file.getFileName().toString())) {
                        parseManifest(file, caps, callers);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (Exception ignored) {}
        this.capPolicies = Map.copyOf(caps);
        this.callerProfiles = Map.copyOf(callers);
    }

    private static void parseManifest(Path file, Map<String, CapPolicy> caps, Map<String, CallerProfile> callers) {
        try {
            JsonNode json = KernelEvent.MAPPER.readTree(file.toFile());
            String id = json.path("id").asText("");
            String type = json.path("type").asText("");
            if (id.isBlank()) return;
            boolean seeInternal = !"agent".equals(type)
                    || json.path("agent").path("seeInternalTools").asBoolean(false);
            callers.put(id, new CallerProfile(type, seeInternal, readSet(json.path("agent").path("toolTags"))));
            for (JsonNode cap : json.path("capabilities")) {
                String capName = cap.path("name").asText("");
                if (capName.isBlank()) continue;
                caps.put(capName, new CapPolicy(
                        type,
                        cap.path("internal").asBoolean(false),
                        readSet(cap.path("tags")),
                        readList(cap.path("allowedCallers")),
                        readList(cap.path("allowedCallerTypes")),
                        readList(cap.path("deniedCallers"))));
            }
        } catch (Exception ignored) {}
    }

    boolean enforceInvoke(KernelEvent event) {
        String caller = event.source();
        if (caller == null || caller.isBlank() || "kernel".equals(caller) || "plugin-lifecycle".equals(caller)) {
            return false;
        }
        String capName;
        try {
            capName = KernelEvent.MAPPER.readTree(event.payload()).path("name").asText("");
        } catch (Exception e) {
            return false;
        }
        if (capName.isBlank() || capName.startsWith("system.capability.")) return false;

        CapPolicy pol = capPolicies.getOrDefault(capName, runtimeCaps.get(capName));
        if (pol == null) return false;

        caller = owner(caller);
        CallerProfile profile = callerProfiles.get(caller);
        String callerType = profile != null ? profile.pluginType() : "";

        String denial = checkAccess(caller, callerType, profile, capName, pol);
        if (denial == null) return false;

        System.err.println("[SECURITY] Blocked " + capName + " from=" + caller + ": " + denial);
        sendDeniedError(event, caller, denial);
        return true;
    }

    /**
     * A plugin's short-lived helper connection (Kiwi's KernelClient: "<pluginId>.client-<suffix>", e.g. a
     * tool reading the vault) is judged as that plugin — never with more access than the plugin has.
     */
    static String owner(String caller) {
        int i = caller.lastIndexOf(".client-");
        return i > 0 ? caller.substring(0, i) : caller;
    }

    static String checkAccess(String caller, String callerType, CallerProfile profile, String capName, CapPolicy pol) {
        if (matchesAny(caller, pol.deniedCallers())) {
            return "caller '" + caller + "' is denied access to " + capName;
        }
        if (!pol.allowedCallers().isEmpty() && !matchesAny(caller, pol.allowedCallers())) {
            return "caller '" + caller + "' is not in allowedCallers for " + capName;
        }
        if (!pol.allowedCallerTypes().isEmpty()
                && (callerType.isBlank() || !pol.allowedCallerTypes().contains(callerType))) {
            return "caller type '" + (callerType.isBlank() ? "unknown" : callerType)
                    + "' is not allowed for " + capName;
        }
        if (pol.internal() && profile != null && "agent".equals(profile.pluginType()) && !profile.seeInternalTools()) {
            return "internal capability " + capName + " is not permitted for agent '" + caller + "'";
        }
        if (profile != null && "agent".equals(profile.pluginType()) && "tool".equals(pol.providerType())
                && !profile.toolTags().isEmpty() && !pol.tags().isEmpty()) {
            boolean tagOverlap = pol.tags().stream().anyMatch(profile.toolTags()::contains);
            if (!tagOverlap) {
                return "capability " + capName + " tags " + pol.tags() + " outside agent '" + caller + "' toolTags";
            }
        }
        return null;
    }

    private void sendDeniedError(KernelEvent origin, String caller, String reason) {
        try {
            String payload = KernelEvent.MAPPER.writeValueAsString(Map.of("reason", "security: " + reason));
            KernelEvent err = KernelEvent.withCorrelation(EVT_ERROR, payload, "kernel",
                    origin.correlationId(), origin.sessionId());
            if (origin.correlationId() != null) {
                bus.sendTo(caller, KernelEvent.MAPPER.writeValueAsString(err));
            } else {
                bus.route(err);
            }
        } catch (Exception ignored) {}
    }

    private static boolean matchesAny(String val, List<String> patterns) {
        if (patterns == null || patterns.isEmpty() || val == null) return false;
        for (String p : patterns) {
            if (p.endsWith("*")) {
                if (val.startsWith(p.substring(0, p.length() - 1))) return true;
            } else if (p.equals(val)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> readList(JsonNode n) {
        if (n == null || !n.isArray() || n.isEmpty()) return List.of();
        List<String> list = new ArrayList<>();
        n.forEach(x -> { String s = x.asText("").strip(); if (!s.isEmpty()) list.add(s); });
        return List.copyOf(list);
    }

    private static Set<String> readSet(JsonNode n) {
        if (n == null || !n.isArray() || n.isEmpty()) return Set.of();
        Set<String> set = new LinkedHashSet<>();
        n.forEach(x -> { String s = x.asText("").strip(); if (!s.isEmpty()) set.add(s); });
        return Collections.unmodifiableSet(set);
    }
}
