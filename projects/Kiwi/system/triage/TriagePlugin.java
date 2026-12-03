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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * TriagePlugin — the first line for problems (no LLM). Every problem becomes a numbered incident
 * (#N) the owner can follow; the ones someone can try to fix go to the troubleshooter.
 *
 *   system.error {source, message}  — a problem nobody resolved (kernel). The runbook
 *                                     (runbook.json: pattern → action) is read first, against the
 *                                     message and, when a plugin stopped, the end of its log:
 *                                       owner  — only the owner can fix it: "⚠️ #N Precisa de você: …"
 *                                       wait   — transient (429, network, a locked file): counted;
 *                                                told once if it repeats waitRepeats times
 *                                       record — counted, nothing said
 *                                     No rule fits → the troubleshooter, as for a failed routine.
 *                                     With the triage alive (triage.alive), channels show its
 *                                     notes instead of the raw system.error.
 *   workflow.dag.error              — a routine run (or a DAG no agent owns) failed: opens an
 *                                     incident "🔧 #N …, estou cuidando", and hands it to the
 *                                     troubleshooter (agent.troubleshoot) — one at a time, budget
 *                                     gated, at most triesPerDay per incident — then closes it with
 *                                     its outcome: ✅ resolved · 💡 proposal · ⚠️ needs you.
 *
 * The same problem again (same signature: source + message without numbers/ids) counts on its open
 * incident instead of opening another (a storm is one incident). At most maxMessages notes per
 * incident besides its closing one; the owner's level (system.triage.level) filters them:
 * detalhado (everything, the troubleshooter's progress too) · normal · mínimo (only what needs them).
 * Incidents survive restarts (data/triage.json, MK8_TRIAGE_FILE) for keepDays.
 *
 * Capabilities: system.triage.incidents {id?, open?} · system.triage.level {level?} ·
 * system.logs.tail {source, lines?} (the end of a plugin's log, secrets and ids masked) ·
 * system.triage.restart {plugin} (the kernel's system.plugin.restart, at most once per plugin
 * every restartMinutes — for the troubleshooter).
 */
public class TriagePlugin {

    static final String SOURCE_ID = "triage";
    static final String ALIVE = "triage.alive";
    static final Set<String> LEVELS = Set.of("detalhado", "normal", "mínimo");

    /** Calls one capability and waits for its answer (KernelClient in production; tests stub it). */
    interface Invoker { KernelClient.Reply invoke(String capability, Object input, long timeoutMs) throws Exception; }

    static volatile Invoker invoker = KernelClient::invoke;
    static volatile Supplier<LocalDateTime> clock = LocalDateTime::now;
    static volatile OutputStream bus;
    static volatile Path stateFile = stateFileDefault();
    static volatile String solver = "agent.troubleshoot", subject = "troubleshooter";
    static volatile long solverTimeoutMs = 900_000;
    static volatile int maxMessages = 4, triesPerDay = 2, keepDays = 7, aliveSeconds = 60, waitRepeats = 3, restartMinutes = 10;
    static volatile Path logsDir = logsDirDefault();
    static volatile List<Rule> rules = List.of();
    static final Map<String, LocalDateTime> restarted = new HashMap<>();
    static final Pattern PLUGIN_STOPPED = Pattern.compile("is down|stopped unexpectedly|did not start within");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,80}");

    /** A runbook rule: when match is found, do action; say is the text, $1 = the first group found. */
    record Rule(String id, Pattern match, String action, String say) {
        String text(Matcher m) {
            String g = "";
            for (int k = 1; k <= m.groupCount() && g.isEmpty(); k++) if (m.group(k) != null) g = m.group(k);
            return say.replace("$1", g);
        }
    }
    static final BlockingQueue<Integer> queue = new LinkedBlockingQueue<>();
    static State state;

    /** One incident; public fields so it is stored as JSON as it is. */
    public static class Incident {
        public int id;
        public String signature, source, title, kind, status, opened, updated, error = "", outcome = "";
        public int count = 1, messages = 0;
        public Map<String, Integer> tries = new TreeMap<>();               // day → tries that day
        public List<String> steps = new ArrayList<>();                      // "HH:MM text"
        @JsonIgnore public boolean open() { return !Set.of("resolvido", "precisa de você", "proposta", "informado").contains(status); }
    }

    public static class State {
        public int next = 1;
        public String level = "normal";
        public List<Incident> incidents = new ArrayList<>();
    }

    public static void main(String[] args) throws Exception {
        KernelEvent.initLogging();
        configure(KernelEvent.MAPPER.readTree(Path.of("plugin.json").toFile()).path("triage"));
        rules = runbook(KernelEvent.MAPPER.readTree(Path.of("runbook.json").toFile()));
        load();
        Log.rawInfo("[TRIAGE] Starting. " + state.incidents.size() + " incident(s), level " + state.level + ", "
                + rules.size() + " runbook rule(s), state " + stateFile + ", logs " + logsDir);
        Thread.ofVirtual().start(TriagePlugin::work);
        LocalDateTime started = clock.get();
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, TriagePlugin::handle, out -> {
            bus = out;
            catchUp(started.minusMinutes(10), clock.get());       // the kernel repeats an error after 10 min
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory())
                    .scheduleAtFixedRate(() -> publish(ALIVE, Map.of("seconds", aliveSeconds)), 0, aliveSeconds, TimeUnit.SECONDS);
        });
    }

    static Path stateFileDefault() {
        String env = System.getenv("MK8_TRIAGE_FILE");
        return env != null && !env.isBlank() ? Path.of(env) : Workspace.PROJECT_ROOT.resolve("data/triage.json");
    }

    static Path logsDirDefault() {
        String env = System.getenv("MK8_LOGS_DIR");
        return env != null && !env.isBlank() ? Path.of(env) : Workspace.PROJECT_ROOT.resolve("logs");
    }

    static List<Rule> runbook(JsonNode book) {
        List<Rule> list = new ArrayList<>();
        for (JsonNode r : book.path("rules"))
            list.add(new Rule(r.path("id").asText(), Pattern.compile(r.path("match").asText(), Pattern.CASE_INSENSITIVE),
                    r.path("action").asText("record"), r.path("say").asText("")));
        return List.copyOf(list);
    }

    static void configure(JsonNode cfg) {
        maxMessages  = cfg.path("maxMessages").asInt(maxMessages);
        triesPerDay  = cfg.path("triesPerDay").asInt(triesPerDay);
        keepDays     = cfg.path("keepDays").asInt(keepDays);
        aliveSeconds = Math.max(5, cfg.path("aliveSeconds").asInt(aliveSeconds));
        waitRepeats  = cfg.path("waitRepeats").asInt(waitRepeats);
        restartMinutes = cfg.path("restartMinutes").asInt(restartMinutes);
        JsonNode s = cfg.path("solver");
        if (s.has("capability"))     solver = s.get("capability").asText();
        if (s.has("subject"))        subject = s.get("subject").asText();
        if (s.has("timeoutSeconds")) solverTimeoutMs = s.get("timeoutSeconds").asLong() * 1000;
    }

    // ── Bus → incidents ───────────────────────────────────────────────────────

    static void handle(String json, OutputStream out) throws Exception {
        if (out != null) bus = out;
        KernelEvent ev = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        JsonNode p = ev.payload() == null ? KernelEvent.MAPPER.createObjectNode() : KernelEvent.MAPPER.readTree(ev.payload());
        switch (ev.type()) {
            case "system.error"       -> systemError(p.path("source").asText("?"), p.path("message").asText(""));
            case "workflow.dag.error" -> workflowError(p);
            case "capability.system.triage.incidents" -> reply(ev, () -> incidents(input(p)), out);
            case "capability.system.triage.level"     -> reply(ev, () -> level(input(p)), out);
            case "capability.system.logs.tail"        -> reply(ev, () -> logsTail(input(p)), out);
            case "capability.system.triage.restart"   -> Thread.ofVirtual().start(() -> {
                try { reply(ev, () -> restart(input(p)), out); } catch (Exception e) { Log.rawInfo("[TRIAGE] restart reply failed: " + e.getMessage()); }
            });
            default -> { }
        }
    }

    /** A problem the kernel reported as unresolved. Routine failures arrive richer as workflow.dag.error. */
    static synchronized void systemError(String source, String message) throws Exception {
        if (message.isBlank() || source.equalsIgnoreCase(SOURCE_ID)) return;    // its own: the channel shows it raw
        if (source.equalsIgnoreCase("workflow") && message.startsWith("routine ")) {
            String routine = message.substring(8).split("\\s+", 2)[0];
            if (message.contains(" suspended")) {
                Incident i = openBySource("rotina " + routine);
                if (i != null) { step(i, "suspensa após falhas seguidas"); say(i, "progress", "⏸️ #" + i.id + " A rotina " + routine + " foi suspensa (falhas seguidas)."); save(); }
            }
            return;                                                              // the failure itself: workflowError
        }
        String tail = PLUGIN_STOPPED.matcher(message).find() ? String.join("\n", tail(source, 30)) : "";
        String text = mask(message) + (tail.isEmpty() ? "" : "\n" + tail);
        Matcher m = null;
        Rule rule = null;
        for (Rule r : rules) if ((m = r.match().matcher(text)).find()) { rule = r; break; }
        Incident i = incident("aviso", source, message, source + ": " + mask(message));
        i.error = abbreviate(text, 3000);
        switch (rule == null ? "solve" : rule.action()) {
            case "owner" -> {
                if (i.count == 1) {
                    i.status = "precisa de você"; i.outcome = "needs_owner";
                    String say = rule.text(m);
                    step(i, "runbook " + rule.id() + ": " + abbreviate(say, 160));
                    say(i, "owner", "⚠️ #" + i.id + " Precisa de você: " + say + " (" + source + ")");
                }
            }
            case "wait" -> {
                if (i.count == 1) { i.status = "informado"; step(i, "runbook " + rule.id() + ": passageiro; aviso se repetir"); }
                if (i.count == waitRepeats) {
                    step(i, "repetiu " + i.count + " vezes");
                    say(i, "notice", "⚠️ #" + i.id + " " + source + ": " + rule.text(m) + " (repetiu " + i.count + " vezes hoje)");
                }
            }
            case "record" -> { if (i.count == 1) { i.status = "informado"; step(i, "runbook " + rule.id() + ": só registrado"); } }
            default -> enqueue(i, "🔧 #" + i.id + " " + source + ": " + abbreviate(mask(message), 200) + ". Estou cuidando.");
        }
        save();
    }

    static final Pattern ERROR_LINE = Pattern.compile("^\\[(\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d)[.\\d]*\\] \\[ERROR\\] \\[([^\\]]+)\\] (.+)$");

    /**
     * The errors logged while the triage was not yet connected (at boot plugins start together,
     * and the kernel reports the same error only once in a while): read back from system.log.
     * One already counted at or after its time (a restart of the triage) is skipped.
     */
    static void catchUp(LocalDateTime from, LocalDateTime to) {
        int n = 0;
        for (String line : lastLines(logsDir.resolve("system.log"))) {
            Matcher m = ERROR_LINE.matcher(line);
            if (!m.matches()) continue;
            LocalDateTime t = LocalDateTime.parse(m.group(1).replace(' ', 'T'));
            if (t.isBefore(from) || !t.isBefore(to) || counted(m.group(2), m.group(3), t)) continue;
            try { systemError(m.group(2), m.group(3)); n++; } catch (Exception e) { Log.rawInfo("[TRIAGE] catch-up: " + e.getMessage()); }
        }
        if (n > 0) Log.rawInfo("[TRIAGE] caught up " + n + " error(s) logged before it connected");
    }

    static synchronized boolean counted(String source, String message, LocalDateTime at) {
        String sig = signature(source, message);
        return state.incidents.stream().anyMatch(i -> i.signature.equals(sig) && !LocalDateTime.parse(i.updated).isBefore(at.withNano(0)));
    }

    /** A routine run, or a DAG no agent will hear about, failed. */
    static synchronized void workflowError(JsonNode p) throws Exception {
        String routine = p.path("routine").asText("");
        if (routine.isEmpty() && !p.path("originAgent").asText("").isEmpty()) return;   // its agent handles it
        String source = routine.isEmpty() ? "workflow " + p.path("workflowId").asText("?") : "rotina " + routine;
        String errors = mask(p.path("errors").isObject() && !p.path("errors").isEmpty() ? p.path("errors").toString() : p.path("summary").asText(""));
        Incident i = incident("falha", source, errors, (routine.isEmpty() ? "O workflow " : "A rotina ") + label(source) + " falhou");
        i.error = errors;
        enqueue(i, "🔧 #" + i.id + " " + i.title + ": " + abbreviate(errors, 200) + ". Estou cuidando.");
        save();
    }

    /**
     * Hands an incident to the troubleshooter — unless it is already on it, or today's tries are
     * spent (then the owner is told once, and later repetitions only count).
     */
    static void enqueue(Incident i, String opening) {
        if (Set.of("tentando", "na fila").contains(i.status)) return;                     // already on it
        String day = clock.get().toLocalDate().toString();
        if (i.tries.getOrDefault(day, 0) >= triesPerDay) {
            if ("precisa de você".equals(i.status)) return;                               // told already
            i.status = "precisa de você";
            step(i, "falhou de novo; tentativas de hoje esgotadas");
            say(i, "owner", "⚠️ #" + i.id + " " + i.title + " de novo. Já tentei " + triesPerDay + " vezes hoje; pergunte \"como está o #" + i.id + "?\".");
            return;
        }
        if (i.count == 1 || !i.open()) say(i, "open", opening);
        i.status = "na fila";
        queue.add(i.id);
    }

    // ── The troubleshooter, one incident at a time ────────────────────────────

    static void work() {
        while (true) {
            try { solve(queue.take()); }
            catch (InterruptedException e) { return; }
            catch (Exception e) { Log.rawInfo("[TRIAGE] solve failed: " + e.getMessage()); }
        }
    }

    static void solve(int id) throws Exception {
        Incident i;
        synchronized (TriagePlugin.class) {
            i = find(id);
            if (i == null || !"na fila".equals(i.status)) return;
            String day = clock.get().toLocalDate().toString();
            i.tries.merge(day, 1, Integer::sum);
            i.status = "tentando";
            step(i, "com o troubleshooter");
            save();
        }
        var auth = invoker.invoke("budget.authorize", Map.of("subject", subject, "spend", Map.of("incident", 1)), 30_000);
        if (auth == null || !auth.ok() || !result(auth).path("allowed").asBoolean(false)) {
            close(i, "needs_owner", "o limite diário do troubleshooter acabou (" + reason(auth) + "); amanhã ele tenta de novo se repetir.");
            return;
        }
        Map<String, Object> in = new LinkedHashMap<>();
        boolean failure = "falha".equals(i.kind);
        in.put("kind", failure ? "failure" : "incident");
        in.put("goal", failure ? i.title.replace(" falhou", "") + " deve rodar sem erro" : i.source + " deve funcionar sem erro");
        in.put("tried", i.source.startsWith("rotina ") ? "routine " + label(i.source) + " (see system.workflow.routine.list)"
                : failure ? i.source : "nothing yet (the system reported it; see system.logs.tail for " + i.source + ")");
        in.put("error", i.error);
        in.put("source", i.source);
        in.put("incident", "#" + i.id);
        in.put("progress", "detalhado".equals(state.level));
        var r = invoker.invoke(solver, in, solverTimeoutMs);
        if (r == null) { close(i, "needs_owner", "o troubleshooter não respondeu a tempo."); return; }
        if (!r.ok()) { close(i, "needs_owner", "o troubleshooter falhou: " + reason(r)); return; }
        String text = result(r).asText("").strip();
        String first = text.lines().findFirst().orElse("");
        String outcome = first.startsWith("OUTCOME:") ? first.substring(8).strip() : "needs_owner";
        String body = first.startsWith("OUTCOME:") ? text.substring(first.length()).strip() : text;
        close(i, outcome, body.isEmpty() ? "(sem detalhes)" : body);
    }

    static synchronized void close(Incident i, String outcome, String text) throws Exception {
        i.outcome = outcome;
        switch (outcome) {
            case "resolved" -> { i.status = "resolvido";       say(i, "closed", "✅ #" + i.id + " Resolvido: " + text); }
            case "proposal" -> { i.status = "proposta";        say(i, "owner",  "💡 #" + i.id + " Proposta: " + text); }
            default         -> { i.status = "precisa de você"; say(i, "owner",  "⚠️ #" + i.id + " Precisa de você: " + text); }
        }
        step(i, i.status + ": " + abbreviate(text, 160));
        save();
    }

    // ── Incidents ─────────────────────────────────────────────────────────────

    /**
     * The incident with this signature — open, or closed within the last day (the same problem
     * again reopens it, so its tries per day still count) — counted once more; or a new one.
     */
    static Incident incident(String kind, String source, String message, String title) {
        String sig = signature(source, message);
        for (Incident i : state.incidents)
            if (i.signature.equals(sig) && (i.open() || recent(i))) {
                i.count++;
                i.updated = now();
                return i;
            }
        Incident i = new Incident();
        i.id = state.next++;
        i.signature = sig; i.source = source; i.kind = kind; i.title = title;
        i.status = "aberto"; i.opened = i.updated = now();
        state.incidents.add(i);
        step(i, "aberto: " + abbreviate(message, 160));
        Log.rawInfo("[TRIAGE] #" + i.id + " opened: " + abbreviate(title, 120));
        return i;
    }

    /** A problem repeating within a day is the same incident; after that it is news again. */
    static boolean recent(Incident i) { return LocalDateTime.parse(i.updated).isAfter(clock.get().minusDays(1)); }

    static Incident openBySource(String source) {
        for (int k = state.incidents.size() - 1; k >= 0; k--)
            if (state.incidents.get(k).source.equals(source) && state.incidents.get(k).open()) return state.incidents.get(k);
        return null;
    }

    static Incident find(int id) { return state.incidents.stream().filter(i -> i.id == id).findFirst().orElse(null); }

    /** Source + message without what changes between repetitions (numbers, ids, times). */
    static String signature(String source, String message) {
        return (source + "|" + message).toLowerCase(Locale.ROOT)
                .replaceAll("[0-9a-f]{8}-[0-9a-f-]{27,}", "#")
                .replaceAll("\\d+", "#").replaceAll("\\s+", " ").strip();
    }

    static void step(Incident i, String text) {
        i.steps.add(clock.get().toLocalTime().withSecond(0).withNano(0) + " " + text);
        i.updated = now();
    }

    /**
     * A note to the owner, if their level wants it and the incident still may speak. Kinds: open,
     * notice, progress, closed (resolved) — normal and detalhado; owner (needs them / proposal) — always.
     */
    static void say(Incident i, String kind, String text) {
        boolean needsOwner = kind.equals("owner");
        if ("mínimo".equals(state.level) && !needsOwner) return;
        if ("progress".equals(kind) && !"detalhado".equals(state.level) && !text.startsWith("⏸️")) return;
        boolean closing = needsOwner || kind.equals("closed");
        if (!closing && i.messages >= maxMessages) return;
        i.messages++;
        publish("owner.notify", Map.of("text", abbreviate(text, 600), "icon", ""));
    }

    // ── Capabilities ──────────────────────────────────────────────────────────

    /** {id} → one incident with its steps; {open:true} → the open ones; {} → the last keepDays. */
    static synchronized Object incidents(JsonNode in) {
        String id = in.path("id").asText("").replace("#", "").strip();
        if (!id.isEmpty()) {
            Incident i = id.matches("\\d+") ? find(Integer.parseInt(id)) : null;
            if (i == null) throw new IllegalArgumentException("no incident #" + id);
            return i;
        }
        boolean onlyOpen = in.path("open").asBoolean(false);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int k = state.incidents.size() - 1; k >= 0; k--) {
            Incident i = state.incidents.get(k);
            if (onlyOpen && !i.open() && !"precisa de você".equals(i.status) && !"proposta".equals(i.status)) continue;
            list.add(Map.of("id", "#" + i.id, "title", i.title, "status", i.status, "count", i.count,
                    "updated", i.updated, "last", i.steps.isEmpty() ? "" : i.steps.getLast()));
        }
        return Map.of("level", state.level, "incidents", list);
    }

    static synchronized Object level(JsonNode in) throws Exception {
        String l = in.path("level").asText("").strip().toLowerCase(Locale.ROOT).replace("minimo", "mínimo");
        if (!l.isEmpty()) {
            if (!LEVELS.contains(l)) throw new IllegalArgumentException("level must be detalhado, normal or mínimo");
            state.level = l;
            save();
            Log.rawInfo("[TRIAGE] level " + l);
        }
        return Map.of("level", state.level);
    }

    /** {source, lines?} → the last lines (≤ 200) of logs/<source>.log, or of system.log for that source; masked. */
    static Object logsTail(JsonNode in) {
        String source = in.path("source").asText("").strip();
        if (!NAME.matcher(source).matches()) throw new IllegalArgumentException("source must be a plugin id, e.g. tool-weather");
        int lines = Math.clamp(in.path("lines").asInt(50), 1, 200);
        List<String> out = tail(source, lines);
        if (out.isEmpty()) throw new IllegalArgumentException("no log for " + source);
        return Map.of("source", source, "lines", out);
    }

    /** The end of a plugin's log, masked — its own file, else its lines in system.log. Empty if none. */
    static List<String> tail(String source, int lines) {
        if (!NAME.matcher(source).matches()) return List.of();
        Path own = ownLog(source);
        List<String> all = own != null ? lastLines(own) : lastLines(logsDir.resolve("system.log")).stream()
                .filter(l -> l.toLowerCase(Locale.ROOT).contains("[" + source.toLowerCase(Locale.ROOT) + "]")).toList();
        return all.subList(Math.max(0, all.size() - lines), all.size()).stream().map(TriagePlugin::mask).toList();
    }

    /** logs/<source>.log, any case (the kernel and Boot name the files by id or by launch name: mcp → MCP.log). */
    static Path ownLog(String source) {
        try (var files = Files.list(logsDir)) {
            return files.filter(f -> f.getFileName().toString().equalsIgnoreCase(source + ".log") && Files.isRegularFile(f))
                    .findFirst().orElse(null);
        } catch (Exception e) { return null; }
    }

    /** The lines in the last 256 KB of a file (logs only grow). */
    static List<String> lastLines(Path file) {
        if (!Files.isRegularFile(file)) return List.of();
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            long start = Math.max(0, f.length() - 262_144);
            byte[] b = new byte[(int) (f.length() - start)];
            f.seek(start);
            f.readFully(b);
            List<String> l = new ArrayList<>(new String(b, StandardCharsets.UTF_8).lines().toList());
            if (start > 0 && !l.isEmpty()) l.removeFirst();                      // a cut line
            return l;
        } catch (Exception e) { return List.of(); }
    }

    static final List<String[]> MASKS = List.of(
            new String[] {"(?i)(bot)\\d{6,}:[A-Za-z0-9_-]{20,}", "$1***"},                     // Telegram bot token
            new String[] {"\\d{6,}:[A-Za-z0-9_-]{30,}", "***"},
            new String[] {"\\b(sk|pk|rk|ghp|gho|xox[abp])[-_][A-Za-z0-9_-]{12,}", "***"},       // API keys
            new String[] {"(?i)\\b(bearer)\\s+[A-Za-z0-9._~+/=-]{8,}", "$1 ***"},
            new String[] {"(?i)([A-Za-z_]*(?:key|token|secret|password|passwd|authorization)[\"']?\\s*[=:]\\s*[\"']?)[^\\s\"',;}]+", "$1***"},
            new String[] {"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}", "***@***"},      // e-mail
            new String[] {"(?<![\\d.:-])-?\\d{7,}(?![\\d.:])", "#id"});                          // chat and account ids

    /** A line with secrets, e-mails and long ids replaced (values of secret-named variables too). */
    static String mask(String line) {
        String s = line;
        for (var e : System.getenv().entrySet())
            if (e.getValue().length() >= 8 && e.getKey().toUpperCase(Locale.ROOT).matches(".*(KEY|TOKEN|SECRET|PASSWORD).*"))
                s = s.replace(e.getValue(), "***");
        for (String[] m : MASKS) s = s.replaceAll(m[0], m[1]);
        return s;
    }

    /** {plugin} → the kernel restarts it; at most once per plugin every restartMinutes. */
    static Object restart(JsonNode in) throws Exception {
        String plugin = in.path("plugin").asText("").strip();
        if (!NAME.matcher(plugin).matches()) throw new IllegalArgumentException("plugin must be a plugin id, e.g. tool-weather");
        synchronized (TriagePlugin.class) {
            LocalDateTime last = restarted.get(plugin);
            if (last != null && last.isAfter(clock.get().minusMinutes(restartMinutes)))
                throw new IllegalArgumentException(plugin + " was restarted at " + last.toLocalTime().withNano(0) + "; wait " + restartMinutes + " minutes");
            restarted.put(plugin, clock.get());
        }
        var r = invoker.invoke("system.plugin.restart", Map.of("id", plugin), 60_000);
        String result = r == null ? "no answer" : r.ok() ? result(r).asText(r.payload()) : reason(r);
        synchronized (TriagePlugin.class) {
            Incident i = openBySource(plugin);
            if (i != null) { step(i, "reiniciado: " + result); save(); }
        }
        Log.rawInfo("[TRIAGE] restart " + plugin + ": " + result);
        if (!result.startsWith("Restarted")) throw new IllegalArgumentException(result);
        return Map.of("plugin", plugin, "result", result);
    }

    // ── State ─────────────────────────────────────────────────────────────────

    static synchronized void load() {
        try {
            state = Files.exists(stateFile) ? KernelEvent.MAPPER.readValue(stateFile.toFile(), State.class) : new State();
        } catch (Exception e) {
            Log.rawInfo("[TRIAGE] state unreadable, starting empty: " + e.getMessage());
            state = new State();
        }
        LocalDateTime cut = clock.get().minusDays(keepDays);
        state.incidents.removeIf(i -> LocalDateTime.parse(i.updated).isBefore(cut));
        for (Incident i : state.incidents)                                 // interrupted by a restart
            if (Set.of("tentando", "na fila").contains(i.status)) { i.status = "precisa de você"; step(i, "interrompido por um reinício"); }
    }

    static synchronized void save() {
        try {
            Files.createDirectories(stateFile.toAbsolutePath().getParent());
            Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
            KernelEvent.MAPPER.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), state);
            Files.move(tmp, stateFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            Log.rawInfo("[TRIAGE] state not saved: " + e.getMessage());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    static String now() { return clock.get().withNano(0).toString(); }

    static String label(String source) { return source.replaceFirst("^(rotina|workflow) ", ""); }

    static String abbreviate(String s, int max) { return s.length() <= max ? s : s.substring(0, max - 1) + "…"; }

    static JsonNode input(JsonNode p) { return p.has("input") ? p.get("input") : p; }

    static JsonNode result(KernelClient.Reply r) throws Exception { return KernelEvent.MAPPER.readTree(r.payload()).path("result"); }

    static String reason(KernelClient.Reply r) {
        if (r == null) return "sem resposta";
        try {
            JsonNode p = KernelEvent.MAPPER.readTree(r.payload());
            return p.path("reason").asText(p.path("result").path("reason").asText(r.payload()));
        } catch (Exception e) { return r.payload(); }
    }

    static void publish(String type, Object payload) {
        OutputStream out = bus;
        if (out == null) return;
        try { PluginBase.publishSafe(KernelEvent.of(type, KernelEvent.MAPPER.writeValueAsString(payload), SOURCE_ID), out); }
        catch (Exception ignored) { }
    }

    interface Answer { Object get() throws Exception; }

    static void reply(KernelEvent origin, Answer answer, OutputStream out) throws Exception {
        String type = "capability.result";
        Object payload;
        try {
            payload = Map.of("result", answer.get());
        } catch (IllegalArgumentException e) { payload = Map.of("reason", e.getMessage()); type = "capability.error"; }
        PluginBase.publish(KernelEvent.withCorrelation(type, KernelEvent.MAPPER.writeValueAsString(payload),
                SOURCE_ID, origin.correlationId(), origin.sessionId()), out);
    }
}
