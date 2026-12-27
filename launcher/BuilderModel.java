// Shared file — included via //SOURCES by Builder.java and tests/BuilderTests.java. No JBang header.

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * BuilderModel — what MK8Builder shows of an application, read from its files: the plugins, how they
 * are connected, the agents' prompts, the options and the keys. No window here. What it writes: the
 * application's .env, one key or variable at a time (save), and, by Overrides, an agent's model and
 * prompt files (saveModel, saveFile) and a system plugin's options (saveOptions).
 *
 * It only puts together what the platform already knows how to read: the plugins (helpers/Plugins),
 * the keys and variables (Onboard) and the agents' tools and prompt (agent/SkillLoader).
 */
final class BuilderModel {

    /** A plugin on the map. {@code missing}: the keys and variables it needs and does not have. {@code changes}: what the owner changed in it. */
    record Box(Plugins.Local plugin, List<String> missing, List<Overrides.Change> changes) {
        /** The changes in plugin.json, not in the files. */
        List<Overrides.Change> fields() { return changes.stream().filter(c -> !c.file()).toList(); }
        /** The change in this file, or null. */
        Overrides.Change file(String name) { return changes.stream().filter(c -> c.field().equals(name)).findFirst().orElse(null); }
        boolean lost() { return changes.stream().anyMatch(Overrides.Change::lost); }
        String id()   { return plugin.id(); }
        String type() { return plugin.type(); }
    }

    /**
     * A variable or key: who uses it and where its value is (null: not set). The value is never kept.
     * {@code personal}: each person's own, the vault's alone. {@code llmUrl}: for an LLM key, the provider that can test it.
     */
    record Variable(String key, String about, List<String> plugins, String source, boolean vault, boolean missing,
                    boolean secret, boolean personal, String llmUrl) {
        /** Whether a value in the application's .env would count: the system's environment comes first. */
        boolean editable() { return !personal && !"OS env".equals(source); }
    }

    /** The fields of plugin.json every plugin has; what is left is the plugin's own options. */
    static final Set<String> COMMON = Set.of("id", "type", "version", "core", "requires", "description", "lifecycle", "launch",
            "subscribes", "wildcardSubscribes", "observe", "publishes", "eventSchemas", "envFrom", "envMeta", "capabilities", "secrets", "setup", "accessPolicy");

    final String name;
    private final Path app;
    final List<Box> boxes;
    final List<Variable> variables;
    /** The plugin.json files that could not be read. */
    final List<String> problems;
    private final String catalog;

    private BuilderModel(Path app, List<Box> boxes, List<Variable> variables, List<String> problems, String catalog) {
        this.app = app; this.name = app.getFileName().toString(); this.boxes = boxes; this.variables = variables; this.problems = problems; this.catalog = catalog;
    }

    static BuilderModel load(Path app) throws Exception {
        Map<String, String> dotEnv = dotEnv(app);
        Onboard.Plan plan = Onboard.discover(app);
        List<Variable> variables = variables(plan, Onboard.keys(app, dotEnv), dotEnv);
        List<Plugins.Local> installed = Plugins.installed(app);
        List<Box> boxes = new ArrayList<>();
        for (Plugins.Local p : installed)
            boxes.add(new Box(p, variables.stream().filter(v -> v.missing() && v.plugins().contains(p.id())).map(Variable::key).toList(),
                    Overrides.of(app, p)));
        return new BuilderModel(app, boxes, variables, plan.problems(), catalog(installed));
    }

    // ── Keys and variables ───────────────────────────────────────────────────

    /** The keys first, then the variables. Missing: an LLM key, or a variable that is not optional, set nowhere. */
    private static List<Variable> variables(Onboard.Plan plan, List<Onboard.KeyStatus> keys, Map<String, String> dotEnv) {
        Map<String, String> about = new HashMap<>();
        plan.envVars().forEach(v -> about.put(v.key(), v.prompt()));
        Map<String, String> llm = new HashMap<>();
        plan.llmKeys().forEach(k -> llm.put(k.envVar(), k.baseUrl()));
        Map<String, Variable> out = new LinkedHashMap<>();
        for (Onboard.KeyStatus k : keys)
            out.put(k.key(), new Variable(k.key(), about.getOrDefault(k.key(), ""), List.copyOf(k.plugins()), k.source(),
                    !k.llm() && k.source() == null, k.llm() && k.source() == null, true, k.personal(), llm.get(k.key())));
        for (Onboard.EnvRequirement v : plan.envVars()) {
            if (out.containsKey(v.key())) continue;
            String source = Onboard.valueSource(v.key(), dotEnv);
            out.put(v.key(), new Variable(v.key(), v.prompt(), v.plugins(), source, false,
                    source == null && !v.optional() && !v.autoGenerated(), v.secret(), false, null));
        }
        return List.copyOf(out.values());
    }

    /** The value now, to edit a variable that is no secret or to test a stored key; "" when it is not set. */
    String value(Variable v) {
        String os = System.getenv(v.key());
        return os != null && !os.isBlank() ? os : dotEnv(app).getOrDefault(v.key(), "");
    }

    private static Map<String, String> dotEnv(Path app) {
        Path root = App.mk8Root(app);
        return root == null ? BootHelper.loadDotEnv(app) : BootHelper.loadDotEnv(root, app);
    }

    /** Why a value cannot be saved. The code names the text the window shows; {@code field}: the option, when it is one. */
    static final class Refused extends Exception {
        final String code, field;
        Refused(String code) { this(code, null); }
        Refused(String code, String field) { super(code); this.code = code; this.field = field; }
    }

    /**
     * Writes one key or variable to the application's .env (BootHelper.updateDotEnv: the other lines
     * stay as they are); null takes it out. Refused: one the environment or the vault decides, no value,
     * and a line break.
     */
    void save(Variable v, String value) throws Exception {
        if (!v.editable()) throw new Refused("fixed");
        if (value != null) {
            value = value.strip();
            if (value.isEmpty()) throw new Refused("empty");
            if (value.chars().anyMatch(Character::isISOControl)) throw new Refused("characters");     // a line break would be another variable
        }
        BootHelper.updateDotEnv(app.resolve(".env"), Collections.singletonMap(v.key(), value));
    }

    // ── An agent's model ─────────────────────────────────────────────────────

    /** The names of an agent's fallback models, in the order they are tried. */
    static List<String> fallbacks(Box b) {
        List<String> out = new ArrayList<>();
        b.plugin().manifest().path("llm").path("fallbacks").forEach(f -> out.add(f.path("model").asText("")));
        return out;
    }

    /** The address of the provider an agent's model is asked from. */
    static String provider(Box b) {
        return LlmEndpoints.endpoints(b.plugin().manifest().path("llm"), new PluginConfig(b.plugin().manifest())).get(0).baseUrl();
    }

    /** Changes the model, the fallbacks (names separated by commas; none: empty) and the token limit of an agent. */
    void saveModel(Box b, String model, String fallbacks, String tokens) throws Exception {
        String name = model.strip();
        if (!name.matches("\\S+")) throw new Refused("model");
        if (!tokens.strip().matches("[1-9]\\d{0,8}")) throw new Refused("tokens");
        List<String> names = Arrays.stream(fallbacks.split(",")).map(String::strip).filter(f -> !f.isEmpty()).toList();
        if (names.stream().anyMatch(f -> !f.matches("\\S+"))) throw new Refused("model");
        Map<String, JsonNode> values = new LinkedHashMap<>();
        AgentConfig c = config(b);
        if (!name.equals(c.llm().modelOrDefault())) values.put("/llm/model", KernelEvent.MAPPER.valueToTree(name));
        if (!names.equals(fallbacks(b))) {
            ArrayNode list = KernelEvent.MAPPER.createArrayNode();
            for (String f : names) {                          // one that was there keeps its provider and limits
                JsonNode same = null;
                for (JsonNode o : b.plugin().manifest().path("llm").path("fallbacks")) if (f.equals(o.path("model").asText())) same = o;
                list.add(same != null ? same : KernelEvent.MAPPER.createObjectNode().put("model", f));
            }
            values.put("/llm/fallbacks", list);
        }
        int limit = Integer.parseInt(tokens.strip());
        if (limit != c.plugin().llmMaxTokens()) values.put("/llm/maxTokens", KernelEvent.MAPPER.valueToTree(limit));
        Overrides.set(app, b.plugin(), values);
    }

    /** Refused when the author changed the type of one of them: the plugin would not read the old choice. */
    void reapply(Box b, Collection<String> fields) throws Exception {
        for (Overrides.Change c : b.changes())
            if (c.lost() && c.now() != null && fields.contains(c.field()) && !fits(c.now(), c.chosen())) throw new Refused("retyped", c.field());
        Overrides.reapply(app, b.plugin(), fields);
    }
    void restore(Box b, Collection<String> fields) throws Exception { Overrides.restore(app, b.plugin(), fields); }

    // ── An agent's prompt files ──────────────────────────────────────────────

    /** The agent's .md files, README.md aside: persona.md, the others of the prompt, then those in subfolders (shared, or read when needed). */
    static List<String> files(Box b) throws Exception {
        Path dir = b.plugin().dir();
        try (var all = Files.walk(dir)) {
            var changed = b.changes().stream().filter(Overrides.Change::file).map(Overrides.Change::field);     // even one an update took away
            return java.util.stream.Stream.concat(changed, all.filter(Files::isRegularFile).map(f -> dir.relativize(f).toString().replace('\\', '/'))
                    .filter(f -> f.endsWith(".md") && !f.equals(SkillLoader.README_FILE))).distinct()
                    .sorted(Comparator.comparing((String f) -> !f.equals(SkillLoader.PERSONA_FILE)).thenComparing(f -> f.contains("/")).thenComparing(f -> f)).toList();
        }
    }

    /** A file's text, with plain line breaks; "" when an update took it away. */
    static String text(Box b, String file) throws Exception { return plain(raw(b, file)); }

    private static String raw(Box b, String file) throws Exception {
        Path f = b.plugin().dir().resolve(file);
        return Files.isRegularFile(f) ? Files.readString(f) : "";
    }

    static String plain(String text) { return text.replace("\r\n", "\n"); }

    /** Saves a file of the agent, with the line breaks it already uses. */
    void saveFile(Box b, String file, String text) throws Exception {
        if (text.isBlank()) throw new Refused("blank");
        boolean windows = raw(b, file).contains("\r\n");
        Overrides.set(app, b.plugin(), Map.of(file, Overrides.text(windows ? plain(text).replace("\n", "\r\n") : text)));
    }

    /** Two texts line by line: '-' only in the first, '+' only in the second, ' ' in both — of these, the two around each difference; "…" where others were left out. */
    static List<String> compare(String first, String second) {
        String[] a = plain(first).split("\n", -1), b = plain(second).split("\n", -1);
        int[][] same = new int[a.length + 1][b.length + 1];                          // lines in common from i, j on
        for (int i = a.length - 1; i >= 0; i--)
            for (int j = b.length - 1; j >= 0; j--)
                same[i][j] = a[i].equals(b[j]) ? same[i + 1][j + 1] + 1 : Math.max(same[i + 1][j], same[i][j + 1]);
        List<String> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.length || j < b.length)
            if (i < a.length && j < b.length && a[i].equals(b[j])) { out.add(" " + a[i++]); j++; }
            else if (j == b.length || i < a.length && same[i + 1][j] >= same[i][j + 1]) out.add("-" + a[i++]);
            else out.add("+" + b[j++]);
        List<String> near = new ArrayList<>();
        for (int n = 0; n < out.size(); n++)
            if (out.subList(Math.max(0, n - 2), Math.min(out.size(), n + 3)).stream().anyMatch(l -> l.charAt(0) != ' ')) near.add(out.get(n));
            else if (near.isEmpty() || !near.getLast().equals("…")) near.add("…");
        return near;
    }

    // ── Connections ──────────────────────────────────────────────────────────

    /** The plugins' capabilities in the shape of system.capability.list, which SkillLoader.discoverTools reads. */
    private static String catalog(List<Plugins.Local> plugins) throws Exception {
        ArrayNode all = KernelEvent.MAPPER.createArrayNode();
        for (Plugins.Local p : plugins)
            for (JsonNode c : p.manifest().path("capabilities")) {
                if (!c.isObject()) continue;
                ObjectNode n = all.addObject();
                n.setAll((ObjectNode) c);
                n.put("capability", c.path("name").asText("")).put("provider", p.id()).put("type", p.type());
            }
        return KernelEvent.MAPPER.writeValueAsString(all);
    }

    Box box(String id) { return boxes.stream().filter(b -> b.id().equals(id)).findFirst().orElse(null); }

    /** The capabilities an agent is given as tools, by the rule the agent itself uses; none for the others. */
    Set<String> tools(Box b) {
        return "agent".equals(b.type()) ? new TreeSet<>(SkillLoader.discoverTools(config(b), catalog).toolToCapability().values()) : Set.of();
    }

    /** The installed plugins this one uses (an agent's tools) or requires. */
    Set<String> uses(Box b) {
        Set<String> capabilities = new HashSet<>(tools(b)), out = new TreeSet<>();
        JsonNode requires = b.plugin().manifest().path("requires");
        requires.path("capabilities").forEach(c -> capabilities.add(c.asText()));
        Set<String> ids = new HashSet<>();
        requires.path("plugins").forEach(p -> ids.add(p.asText()));
        for (Box o : boxes) {
            if (o.id().equals(b.id())) continue;
            boolean offers = false;
            for (JsonNode c : o.plugin().manifest().path("capabilities")) offers |= capabilities.contains(c.path("name").asText(""));
            if (offers || ids.contains(o.id())) out.add(o.id());
        }
        return out;
    }

    // ── Details ──────────────────────────────────────────────────────────────

    static AgentConfig config(Box b) { return AgentConfig.of(new PluginConfig(b.plugin().manifest())); }

    /** The fixed part of an agent's prompt, built by the code the agent runs; the team is added when it is live. */
    static String prompt(Box b) throws Exception {
        AgentConfig c = config(b);
        String dir = c.agent() == null || c.agent().skillsDir() == null ? "." : c.agent().skillsDir();
        return SkillLoader.loadSystemPrompt(b.plugin().dir().resolve(dir).normalize().toString(), c);
    }

    // ── A system plugin's options ────────────────────────────────────────────

    /** The plugin's own options by their place in plugin.json: "/heartbeat/intervalSeconds" → 900. A list is one value; an empty object has nothing to choose. */
    static Map<String, JsonNode> options(Box b) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        b.plugin().manifest().properties().forEach(f -> { if (!COMMON.contains(f.getKey())) flatten("/" + escaped(f.getKey()), f.getValue(), out); });
        return out;
    }

    private static void flatten(String path, JsonNode n, Map<String, JsonNode> out) {
        if (n.isObject()) n.properties().forEach(f -> flatten(path + "/" + escaped(f.getKey()), f.getValue(), out));
        else if (!n.isNull()) out.put(path, n);
    }

    private static String escaped(String name) { return name.replace("~", "~0").replace("/", "~1"); }

    /** The author's value, which gives the option its type; the one there now when no choice of the owner's is in its place. */
    private static JsonNode model(Box b, String field) {
        Overrides.Change c = b.file(field);
        return c == null || c.lost() || c.original() == null ? b.plugin().manifest().at(field) : c.original();
    }

    /** What the option is: integer, number, boolean, text or list. */
    static String kind(Box b, String field) { return kind(model(b, field)); }

    private static String kind(JsonNode n) {
        return n.isIntegralNumber() ? "integer" : n.isNumber() ? "number" : n.isBoolean() ? "boolean" : n.isTextual() ? "text" : n.isArray() ? "list" : "object";
    }

    /** Whether a value has the type of another; a list, also that of its items. */
    private static boolean fits(JsonNode type, JsonNode value) {
        if (type.isArray() && value.isArray() && !type.isEmpty()) {
            for (JsonNode item : value) if (!fits(type.get(0), item)) return false;
            return true;
        }
        return kind(type).equals(kind(value)) || "number".equals(kind(type)) && value.isNumber();
    }

    /** A value as it is typed in the window: a text as it is, the others in JSON. */
    static String typed(JsonNode value) { return value.isTextual() ? value.asText() : value.toString(); }

    /** Saves the options typed, all or none: each has to be of the author's type. */
    void saveOptions(Box b, Map<String, String> typed) throws Exception {
        Map<String, JsonNode> values = new LinkedHashMap<>();
        for (var t : typed.entrySet()) {
            JsonNode type = model(b, t.getKey()), value;
            try {
                value = type.isTextual() ? Overrides.text(t.getValue())
                        : KernelEvent.MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(t.getValue());
            } catch (JsonProcessingException e) { throw new Refused(kind(type), t.getKey()); }
            if (!fits(type, value)) throw new Refused(kind(type), t.getKey());
            if (!value.equals(b.plugin().manifest().at(t.getKey()))) values.put(t.getKey(), value);
        }
        Overrides.set(app, b.plugin(), values);
    }

    /** What the author says of the plugin, options included; "" without a README. */
    static String readme(Box b) throws Exception { return text(b, SkillLoader.README_FILE); }

    // ── The plugins on mk8.tools ─────────────────────────────────────────────

    /** A plugin to install, update or remove. {@code latest}: on mk8.tools (null: not there); {@code installed}: here (null: not installed). */
    record Offer(String id, String type, String latest, String installed, String author, String about, boolean core) {
        boolean newer() { return latest != null && installed != null && Plugins.compareVersions(latest, installed) > 0; }
    }

    /** The plugins of the catalog and the ones installed, by id, that have every word of {@code search}. */
    List<Offer> offers(JsonNode catalog, String search) {
        Map<String, Offer> all = new TreeMap<>();
        Map<String, String> words = new HashMap<>();
        for (Box b : boxes) {
            all.put(b.id(), new Offer(b.id(), b.type(), null, b.plugin().version(), "", b.plugin().manifest().path("description").asText(""), b.plugin().core()));
            words.put(b.id(), b.plugin().manifest().path("capabilities").toString());
        }
        for (JsonNode p : catalog) {
            String id = p.path("id").asText("");
            Offer here = all.get(id);
            all.put(id, new Offer(id, p.path("type").asText(""), p.path("latestVersion").asText(""), here == null ? null : here.installed(),
                    p.path("author").path("username").asText(""), p.path("description").asText(""), here != null && here.core()));
            words.merge(id, p.path("tags") + " " + p.path("capabilities"), String::concat);
        }
        String[] wanted = search.strip().toLowerCase(Locale.ROOT).split("\\s+");
        return all.values().stream().filter(o -> {
            String text = (o.id() + " " + o.type() + " " + o.author() + " " + o.about() + " " + words.get(o.id())).toLowerCase(Locale.ROOT);
            return Arrays.stream(wanted).allMatch(text::contains);
        }).toList();
    }

    // ── Language ─────────────────────────────────────────────────────────────

    static final List<String> LANGUAGES = List.of("en-US", "pt-BR");

    /** The language chosen before, when it is one we have; else the system's: Portuguese → pt-BR, any other → en-US. */
    static String language(String saved, Locale system) {
        if (saved != null && LANGUAGES.contains(saved)) return saved;
        return "pt".equals(system.getLanguage()) ? "pt-BR" : "en-US";
    }

    static Path preferences() { return Path.of(System.getProperty("user.home"), ".mk8", "builder.properties"); }

    /** The language saved in {@code file}, or null (no file, or unreadable). */
    static String savedLanguage(Path file) {
        Properties p = new Properties();
        try (var in = Files.newBufferedReader(file)) { p.load(in); } catch (Exception e) { return null; }
        return p.getProperty("language");
    }

    static void saveLanguage(Path file, String language) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "language=" + language + "\n");
    }
}
