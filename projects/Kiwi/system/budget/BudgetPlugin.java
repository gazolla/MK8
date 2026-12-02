///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/Log.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/Workspace.java
//SOURCES ../../helpers/KernelClient.java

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
 * The owner in the loop (steps outside a subject's allow-list, e.g. irreversible ones):
 *   budget.approval.request {dag, summary}  → the caller asks; the owner is told (owner.notify)
 *   budget.approval.list {subject?, status?}
 *   budget.approval.decide {approvalId, decision: grant|deny}   — only "approvals.grantors"
 *   authorize {…, dag, approvalId}          → a capability outside the allow-list passes only
 *       with a granted, unexpired, unused approval of that exact DAG (canonical hash), once
 * Pending requests expire after pendingHours, unused grants after grantedHours.
 *
 * Callers that gate an action (the workflow engine before a DAG, the heartbeat before a cycle)
 * call authorize themselves, so the limit holds whatever an LLM decides. Usage is kept per local
 * day in data/budget.json (MK8_BUDGET_FILE) and survives restarts.
 */
public class BudgetPlugin {

    static final String SOURCE_ID = "budget";
    static final Object LOCK = new Object();

    record Policy(Map<String, Integer> daily, List<String> capabilities, boolean additiveOnly) {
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
    static volatile java.util.function.Supplier<java.time.Instant> now = java.time.Instant::now;
    static volatile Path approvalsFile = stateFile.resolveSibling("approvals.json");
    static volatile Set<String> grantors = Set.of();
    static volatile int pendingHours = 48, grantedHours = 24, keepDays = 7;
    // Capabilities whose task creates a plugin: only a DAG with one may carry grants.
    static volatile Set<String> creators = Set.of("agent.create");
    // Names the kernel catalog lists now (a grant must name a capability that does not exist yet).
    static volatile java.util.function.Supplier<Set<String>> catalogNames = BudgetPlugin::catalogFromKernel;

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
            p.put(e.getKey(), new Policy(Map.copyOf(daily), caps == null ? null : List.copyOf(caps),
                    e.getValue().path("additiveOnly").asBoolean(false)));
        });
        policies = Map.copyOf(p);
        JsonNode a = cfg.path("approvals");
        Set<String> g = new HashSet<>();
        a.path("grantors").forEach(v -> g.add(v.asText()));
        grantors = Set.copyOf(g);
        pendingHours = a.path("pendingHours").asInt(48);
        grantedHours = a.path("grantedHours").asInt(24);
        keepDays     = a.path("keepDays").asInt(7);
        if (a.has("creators")) {
            Set<String> c = new HashSet<>();
            a.path("creators").forEach(v -> c.add(v.asText()));
            creators = Set.copyOf(c);
        }
    }

    static void handle(String json, OutputStream out) throws Exception {
        Log.configure(SOURCE_ID, out);
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        try {
            Object result = switch (event.type()) {
                case "capability.budget.authorize" -> authorize(input(event));
                case "capability.budget.status"    -> status(input(event).path("subject").asText(null));
                case "capability.budget.approval.request" -> requestApproval(event.source(), input(event), out);
                case "capability.budget.approval.list"    -> listApprovals(input(event));
                case "capability.budget.approval.decide"  -> decideApproval(event.source(), input(event), out);
                case "capability.owner.inform"            -> inform(event.source(), input(event), out);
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
        String owned = awaitingOther(subject, in.path("dag"));
        if (owned != null) return deny(subject, owned);
        Policy policy = policies.get(subject);
        if (policy == null) return Map.of("allowed", true, "unlimited", true);

        String overwrite = policy.additiveOnly() ? overwriting(in.path("dag")) : null;
        if (overwrite != null) return deny(subject, overwrite);

        synchronized (LOCK) {
            Set<String> learned = learned(loadApprovals(), subject);
            String outside = null;
            for (JsonNode c : in.path("capabilities"))
                if (!policy.allows(c.asText()) && !learned.contains(c.asText())) { outside = c.asText(); break; }

            // A capability outside the allow-list passes only with the owner's approval of this
            // exact DAG: granted, unexpired, unused, same subject and same canonical hash.
            ObjectNode approval = null;
            if (outside != null) {
                String approvalId = in.path("approvalId").asText("");
                if (approvalId.isEmpty())
                    return deny(subject, "capability " + outside + " is not allowed for " + subject
                            + " without the owner's approval (allowed: " + policy.capabilities() + (learned.isEmpty() ? "" : " + created " + learned)
                            + "); ask with budget.approval.request");
                ObjectNode approvals = loadApprovals();
                approval = find(approvals, approvalId);
                String why = approval == null ? "unknown approval " + approvalId
                        : !subject.equals(approval.path("subject").asText()) ? "approval " + approvalId + " is not for " + subject
                        : !"granted".equals(approval.path("status").asText()) ? "approval " + approvalId + " is " + approval.path("status").asText()
                        : !approval.path("dagHash").asText().equals(dagHash(in.path("dag"))) ? "the DAG differs from the one approved in " + approvalId
                        : null;
                if (why != null) return deny(subject, why);
            }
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
            if (approval != null) {                                     // one approval, one execution
                ObjectNode approvals = loadApprovals();
                ObjectNode a = find(approvals, approval.path("id").asText());
                a.put("status", "used");
                a.put("usedAt", now.get().toString());
                // A creation approved with grants: the subject may use the new capability on its own.
                var have = approvals.withObject("/learned").withArray(subject);
                for (JsonNode g : a.path("grants"))
                    if (!learned.contains(g.asText())) have.add(g.asText());
                saveApprovals(approvals);
            }
            Log.rawInfo("[BUDGET] " + subject + " spent " + items.stream().map(i -> i.getKey() + "=" + i.getValue()).toList()
                    + " remaining " + remaining + (approval != null ? " with approval " + approval.path("id").asText() : ""));
            return Map.of("allowed", true, "remaining", remaining);
        }
    }

    // ── Approvals (owner in the loop for steps outside the allow-list) ────────

    /**
     * budget.approval.request {dag, summary} — the caller asks the owner to approve one DAG it may
     * not run on its own. The owner is told through owner.notify (Telegram, console); the same
     * pending DAG asked twice returns the existing request.
     */
    static Map<String, Object> requestApproval(String caller, JsonNode in, OutputStream out) throws Exception {
        JsonNode dag = in.path("dag");
        if (dag.isTextual()) dag = KernelEvent.MAPPER.readTree(dag.asText());
        if (!dag.path("tasks").isArray() || dag.path("tasks").isEmpty()) throw new IllegalArgumentException("dag with tasks is required");
        String summary = in.path("summary").asText("").strip();
        if (summary.isEmpty()) throw new IllegalArgumentException("summary is required: what will be done, in the owner's language");
        Policy policy = policies.get(caller);
        String overwrite = policy != null && policy.additiveOnly() ? overwriting(dag) : null;
        if (overwrite != null) throw new IllegalArgumentException(overwrite);
        List<String> grants = grants(dag, in.path("grants"));
        String hash = dagHash(dag);
        synchronized (LOCK) {
            ObjectNode approvals = loadApprovals();
            for (JsonNode a : approvals.path("approvals"))
                if (caller.equals(a.path("subject").asText()) && hash.equals(a.path("dagHash").asText())
                        && Set.of("pending", "granted").contains(a.path("status").asText()))
                    return view(a);
            ObjectNode a = ((com.fasterxml.jackson.databind.node.ArrayNode) approvals.get("approvals")).addObject();
            a.put("id", UUID.randomUUID().toString().substring(0, 8));
            a.put("subject", caller);
            a.put("summary", summary);
            a.put("dagHash", hash);
            a.set("dag", dag);
            if (!grants.isEmpty()) a.set("grants", KernelEvent.MAPPER.valueToTree(grants));
            a.put("status", "pending");
            a.put("createdAt", now.get().toString());
            a.put("expiresAt", now.get().plusSeconds(pendingHours * 3600L).toString());
            saveApprovals(approvals);
            Log.rawInfo("[BUDGET] approval " + a.path("id").asText() + " requested by " + caller + ": " + summary);
            publish("owner.notify", Map.of("text", caller + " pede sua aprovação (" + a.path("id").asText() + "): " + summary
                    + (grants.isEmpty() ? "" : " Depois poderá usar sozinho: " + String.join(", ", grants) + ".")
                    + " — responda aprovando ou negando."), out);
            publish("approval.requested", view(a), out);
            return view(a);
        }
    }

    /** budget.approval.list {subject?, status?} — requests, newest first (expired ones marked). */
    static List<Map<String, Object>> listApprovals(JsonNode in) throws Exception {
        String subject = in.path("subject").asText(""), status = in.path("status").asText("");
        synchronized (LOCK) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (JsonNode a : loadApprovals().path("approvals"))
                if ((subject.isEmpty() || subject.equals(a.path("subject").asText()))
                        && (status.isEmpty() || status.equals(a.path("status").asText())))
                    list.add(0, view(a));
            return list;
        }
    }

    /**
     * budget.approval.decide {approvalId, decision: grant|deny, note?} — the owner's answer. Only
     * "approvals.grantors" (the assistant, relaying what the owner said) may decide; the agent
     * that asked can never approve itself.
     */
    static Map<String, Object> decideApproval(String caller, JsonNode in, OutputStream out) throws Exception {
        if (!grantors.contains(caller))
            throw new IllegalArgumentException("only " + grantors + " can decide approvals, not " + caller);
        String id = in.path("approvalId").asText("").strip();
        String decision = in.path("decision").asText("").strip().toLowerCase(Locale.ROOT);
        if (!Set.of("grant", "deny").contains(decision)) throw new IllegalArgumentException("decision must be grant or deny");
        synchronized (LOCK) {
            ObjectNode approvals = loadApprovals();
            ObjectNode a = find(approvals, id);
            if (a == null) throw new IllegalArgumentException("unknown approval " + id);
            if (!"pending".equals(a.path("status").asText()))
                throw new IllegalArgumentException("approval " + id + " is already " + a.path("status").asText());
            a.put("status", decision.equals("grant") ? "granted" : "denied");
            a.put("decidedAt", now.get().toString());
            if (in.hasNonNull("note")) a.put("note", in.get("note").asText());
            if (decision.equals("grant")) a.put("expiresAt", now.get().plusSeconds(grantedHours * 3600L).toString());
            saveApprovals(approvals);
            Log.rawInfo("[BUDGET] approval " + id + " " + a.path("status").asText() + " by " + caller);
            Map<String, Object> v = view(a);
            publish("approval.decided", v, out);
            return v;
        }
    }

    static Map<String, Object> view(JsonNode a) {
        Map<String, Object> v = new LinkedHashMap<>();
        for (String f : List.of("id", "subject", "status", "summary", "createdAt", "expiresAt", "decidedAt", "note"))
            if (a.hasNonNull(f)) v.put(f, a.get(f).asText());
        v.put("approvalId", a.path("id").asText());
        if (a.has("grants")) v.put("grants", a.get("grants"));
        v.put("dag", a.path("dag"));
        return v;
    }

    /**
     * grants — capabilities the subject may use on its own once this approval is used: the ones
     * the approved DAG creates. Only a DAG with a creator task may carry them, and each must be a
     * tool.* or agent.* name the catalog does not list yet (a grant never widens access to an
     * existing capability). An unreadable catalog refuses the grants (fail closed).
     */
    static List<String> grants(JsonNode dag, JsonNode requested) {
        List<String> grants = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (requested.isArray()) requested.forEach(g -> names.add(g.asText("")));
        else names.addAll(List.of(requested.asText("").split(",")));       // "a, b" from an LLM tool call
        for (String g : names) { String n = g.strip(); if (!n.isEmpty() && !grants.contains(n)) grants.add(n); }
        if (grants.isEmpty()) return grants;
        boolean creates = false;
        for (JsonNode t : dag.path("tasks")) creates |= creators.contains(t.path("capability").asText());
        if (!creates) throw new IllegalArgumentException("grants are only for a DAG that creates a capability (" + creators + ")");
        Set<String> existing;
        try { existing = catalogNames.get(); }
        catch (Exception e) { throw new IllegalArgumentException("cannot check grants against the catalog: " + e.getMessage()); }
        for (String g : grants) {
            if (!g.matches("(tool|agent)\\.[a-z0-9][a-z0-9._-]*"))
                throw new IllegalArgumentException("grant " + g + " must be a tool.* or agent.* capability name");
            if (existing.contains(g))
                throw new IllegalArgumentException("grant " + g + " already exists: a grant is only for the new capability the DAG creates");
        }
        return grants;
    }

    /**
     * A DAG another subject asked approval for (pending or granted) is that subject's to run, once:
     * whoever relays the owner's answer (the assistant, unlimited) must not run it too.
     */
    static String awaitingOther(String subject, JsonNode dag) throws Exception {
        if (dag == null || dag.isMissingNode() || dag.isNull()) return null;
        String hash = dagHash(dag);
        synchronized (LOCK) {
            for (JsonNode a : loadApprovals().path("approvals"))
                if (hash.equals(a.path("dagHash").asText()) && !subject.equals(a.path("subject").asText())
                        && Set.of("pending", "granted").contains(a.path("status").asText()))
                    return "this DAG is approval " + a.path("id").asText() + " of " + a.path("subject").asText()
                            + " (" + a.path("status").asText() + "): only " + a.path("subject").asText() + " runs it";
        }
        return null;
    }

    /** Additive only: a task that would replace an installed plugin (overwrite: true). */
    static String overwriting(JsonNode dag) throws Exception {
        if (dag != null && dag.isTextual()) dag = KernelEvent.MAPPER.readTree(dag.asText());
        if (dag == null) return null;
        for (JsonNode t : dag.path("tasks"))
            if (t.path("input").path("overwrite").asText("false").equalsIgnoreCase("true"))
                return "task " + t.path("id").asText() + " would replace an existing plugin (overwrite): creation is additive only";
        return null;
    }

    /** Capabilities a subject gained from used creation approvals. */
    static Set<String> learned(ObjectNode approvals, String subject) {
        Set<String> s = new LinkedHashSet<>();
        approvals.path("learned").path(subject).forEach(c -> s.add(c.asText()));
        return s;
    }

    static Set<String> catalogFromKernel() {
        try {
            var reply = KernelClient.invoke("system.capability.list", Map.of(), 10_000);
            if (reply == null || !reply.ok()) throw new IllegalStateException("no catalog answer");
            Set<String> names = new HashSet<>();
            KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(reply.payload()).path("result").asText("[]"))
                    .forEach(c -> names.add(c.path("capability").asText()));
            return names;
        } catch (RuntimeException e) { throw e; }
        catch (Exception e) { throw new IllegalStateException(e.getMessage(), e); }
    }

    static ObjectNode find(ObjectNode approvals, String id) {
        for (JsonNode a : approvals.path("approvals")) if (id.equals(a.path("id").asText())) return (ObjectNode) a;
        return null;
    }

    /** SHA-256 of the DAG with sorted keys: the same DAG always hashes the same, whatever its formatting. */
    static String dagHash(JsonNode dag) throws Exception {
        if (dag == null || dag.isMissingNode() || dag.isNull()) return "";
        if (dag.isTextual()) dag = KernelEvent.MAPPER.readTree(dag.asText());
        var sorted = KernelEvent.MAPPER.copy().configure(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        String canonical = sorted.writeValueAsString(sorted.treeToValue(dag, Object.class));
        byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(h);
    }

    /** Approvals file, with stale requests marked expired and decided ones older than keepDays dropped. */
    static ObjectNode loadApprovals() throws Exception {
        ObjectNode root;
        if (Files.exists(approvalsFile)) root = (ObjectNode) KernelEvent.MAPPER.readTree(approvalsFile.toFile());
        else { root = KernelEvent.MAPPER.createObjectNode(); root.putArray("approvals"); }
        var t = now.get();
        var keep = KernelEvent.MAPPER.createArrayNode();
        for (JsonNode n : root.path("approvals")) {
            ObjectNode a = (ObjectNode) n;
            String st = a.path("status").asText();
            if (Set.of("pending", "granted").contains(st) && java.time.Instant.parse(a.path("expiresAt").asText()).isBefore(t))
                a.put("status", "expired");
            boolean old = !Set.of("pending", "granted").contains(a.path("status").asText())
                    && java.time.Instant.parse(a.path("createdAt").asText()).isBefore(t.minusSeconds(keepDays * 86400L));
            if (!old) keep.add(a);
        }
        root.set("approvals", keep);
        return root;
    }

    static void saveApprovals(ObjectNode root) throws Exception {
        Files.createDirectories(approvalsFile.toAbsolutePath().getParent());
        Path tmp = approvalsFile.resolveSibling(approvalsFile.getFileName() + ".tmp");
        Files.writeString(tmp, root.toPrettyString());
        Files.move(tmp, approvalsFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static void publish(String type, Object payload, OutputStream out) throws Exception {
        if (out == null) return;
        PluginBase.publish(KernelEvent.of(type, KernelEvent.MAPPER.writeValueAsString(payload), SOURCE_ID), out);
    }

    static Map<String, Object> status(String subject) throws Exception {
        synchronized (LOCK) {
            ObjectNode state = load();
            ObjectNode approvals = loadApprovals();
            Map<String, Object> subjects = new LinkedHashMap<>();
            for (var e : new TreeMap<>(policies).entrySet()) {
                if (subject != null && !subject.isBlank() && !subject.equals(e.getKey())) continue;
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("daily", e.getValue().daily());
                s.put("usedToday", state.path("used").path(e.getKey()));
                Set<String> learned = learned(approvals, e.getKey());
                if (e.getValue().capabilities() == null) s.put("capabilities", "any");
                else {
                    List<String> caps = new ArrayList<>(e.getValue().capabilities());
                    learned.forEach(c -> { if (!caps.contains(c)) caps.add(c); });
                    s.put("capabilities", caps);
                }
                if (!learned.isEmpty()) s.put("created", learned);
                subjects.put(e.getKey(), s);
            }
            return Map.of("date", state.path("date").asText(), "subjects", subjects,
                    "note", "subjects not listed are unlimited");
        }
    }

    static final int INFORM_MAX_CHARS = 500;

    /**
     * A short note from an agent to the owner (owner.notify, shown in every owner conversation).
     * Each note spends one "notify" from the caller's daily budget (DRY: the same counting as
     * authorize), so an agent with a policy can only say a few things a day.
     */
    static Map<String, Object> inform(String caller, JsonNode in, OutputStream out) throws Exception {
        String text = in.path("text").asText("").strip();
        if (text.isEmpty()) throw new IllegalArgumentException("text is required");
        if (text.length() > INFORM_MAX_CHARS)
            throw new IllegalArgumentException("text too long (" + text.length() + " chars, max " + INFORM_MAX_CHARS
                    + "): say only what the owner must know");
        Map<String, Object> ok = authorize(KernelEvent.MAPPER.valueToTree(Map.of("subject", caller, "spend", Map.of("notify", 1))));
        if (!Boolean.TRUE.equals(ok.get("allowed"))) return Map.of("sent", false, "reason", ok.get("reason"));
        publish("owner.notify", Map.of("text", "📌 " + caller + ": " + text), out);
        Log.rawInfo("[BUDGET] " + caller + " informed the owner (" + text.length() + " chars)");
        return Map.of("sent", true);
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
