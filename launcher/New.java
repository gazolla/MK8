///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../kernel/KernelSocket.java
//SOURCES ../kernel/Jbang.java
//SOURCES ../kernel/ProcessTree.java
//SOURCES ../helpers/Recipe.java
//SOURCES ../helpers/Plugins.java
//SOURCES ../helpers/PqTls.java
//SOURCES ../helpers/RegistryClient.java
//SOURCES template/helpers/KernelClient.java
//SOURCES App.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * New — builds an application from a recipe: jbang mk8 new <recipe> <name>.
 *
 *   1. checks the name (projects/<name> must not exist) and the recipe (helpers/Recipe.java), and
 *      that this platform meets the recipe's "platform"
 *   2. gets each plugin's exact version through the package cache (~/.mk8/cache, SHA-256 checked;
 *      --offline uses only the cache), and what their requires add (latest versions)
 *   3. assembles everything in projects/_new-<name>/: the app template (Start.java, the guaranteed
 *      helpers), each plugin in the folder of its type, empty data/ logs/ mind/ workspace/, app.json
 *   4. verifies it: every plugin compiles; an isolated boot (its own socket and state, in a temporary
 *      folder — safe beside a running application) registers every declared capability and the
 *      recipe's front door; every regression.json case passes, as the plugin installer checks them
 *      (a plugin with a setup step — a browser, a token — may fail its cases until that step runs
 *      in the onboarding: those are told, not fatal)
 *   5. activates it: projects/_new-<name> becomes projects/<name> — all or nothing, a failure
 *      leaves nothing behind
 *   6. offers the onboarding (with a console), then says how to start it.
 *
 * The recipe comes from mk8.tools: <recipe> is its latest version, <recipe>@<version> an exact one;
 * kept in the package cache, so --offline uses the cached copy. A recipe the registry does not have
 * falls back to the repository's test copy, recipes/<recipe>.json. --recipe-file <path> uses a local
 * recipe. --no-verify skips step 4 (tests of the generator).
 */
public class New {

    static final List<String> INSTANCE_VARS = List.of(
        "MK8_LOGS_DIR", "MK8_MIND_DIR", "MK8_WORKSPACE_DIR", "MK8_SCRATCH_DIR", "MK8_VAULT_DIR",
        "MK8_BUDGET_FILE", "MK8_WORKFLOW_DB", "MK8_TRIAGE_FILE", "MK8_SESSIONS_DIR", "MK8_MCP_CONFIG");
    static final List<String> GUARANTEED = List.of("KernelClient", "SecretClient", "Net", "Workspace");
    static final int BOOT_TIMEOUT_SEC = 240;
    static final String USAGE = "usage: jbang mk8 new <recipe>[@version] <name> [--recipe-file f] [--offline] [--no-onboard]";
    static final boolean PQ_TLS = PqTls.enable();              // before RegistryClient makes its HttpClient

    /** One plugin of the application: where it comes from and what it declares. */
    record Part(String id, String version, String type, String sha256, String author, JsonNode manifest, byte[] zip, boolean dependency) {}

    public static void main(String[] args) throws Exception {
        System.setProperty("mk8.logging.redirected", "true");     // a command for people: no log timestamps
        List<String> pos = new ArrayList<>();
        String recipeFile = null;
        boolean offline = false, verify = true, onboard = true;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--recipe-file" -> {
                    if (i + 1 >= args.length || args[i + 1].startsWith("--")) fail("--recipe-file needs a value\n" + USAGE);
                    recipeFile = args[++i];
                }
                case "--offline"     -> offline = true;
                case "--no-verify"   -> verify = false;
                case "--no-onboard"  -> onboard = false;
                default -> {
                    if (args[i].startsWith("--recipe-file=")) recipeFile = args[i].substring(14);
                    else if (args[i].startsWith("-")) fail("unknown flag " + args[i]);
                    else pos.add(args[i]);
                }
            }
        }
        if (pos.size() != 2 && !(pos.size() == 1 && recipeFile != null))
            fail(USAGE);
        Path root = App.mk8Root(Path.of(System.getProperty("user.dir")));
        if (root == null) fail("run inside the MK8 folder");
        String name = pos.get(pos.size() - 1);
        try {
            Path app = recipeFile != null
                    ? build(root, Path.of(recipeFile), name, offline, verify)
                    : build(root, pos.get(0), name, offline, verify);
            System.out.println("\n✓ " + name + " is ready: " + root.relativize(app));
            if (onboard && System.console() != null) {
                System.out.println();
                new ProcessBuilder(Jbang.cmd("jbang", root.resolve("launcher/Onboard.java").toString(), "--app=" + name))
                        .directory(app.toFile()).inheritIO().start().waitFor();
            } else {
                System.out.println("  Set it up:  jbang mk8 onboard " + name);
            }
            System.out.println("  Start it:   jbang mk8 start " + name);
        } catch (Problem p) {
            System.err.println("\n✗ " + p.getMessage());
            System.exit(1);
        }
    }

    /** jbang mk8 recipes [search]: the recipes on mk8.tools. */
    static void recipes(String[] args) {
        System.setProperty("mk8.logging.redirected", "true");
        try {
            JsonNode items = RegistryClient.recipes(String.join(" ", args));
            if (items.isEmpty()) { System.out.println("No recipes on " + RegistryClient.base + (args.length > 0 ? " for '" + String.join(" ", args) + "'" : "") + "."); return; }
            for (JsonNode r : items)
                System.out.printf("%-20s %-10s %3d plugins  @%-14s %s%n", r.path("name").asText(), r.path("latestVersion").asText(),
                        r.path("plugins").size(), r.path("author").path("username").asText(), r.path("description").asText());
            System.out.println("\nBuild one:  jbang mk8 new <recipe> <name>");
        } catch (IllegalArgumentException notThere) {
            System.out.println(RegistryClient.base + " has no recipe registry yet.");
        } catch (Exception e) {
            System.err.println("mk8 recipes: could not reach " + RegistryClient.base + ": " + e.getMessage());
            System.exit(1);
        }
    }

    /** A failure the owner can act on (no stack trace). */
    static final class Problem extends Exception { Problem(String m) { super(m); } }

    static void fail(String msg) { System.err.println("mk8 new: " + msg); System.exit(2); }

    /** From a recipe file (--recipe-file). */
    static Path build(Path root, Path recipeFile, String name, boolean offline, boolean verify) throws Exception {
        if (!Files.isRegularFile(recipeFile)) throw new Problem("no recipe at " + recipeFile);
        JsonNode recipe;
        try { recipe = KernelEvent.MAPPER.readTree(recipeFile.toFile()); }
        catch (Exception e) { throw new Problem("the recipe " + recipeFile.getFileName() + " is not valid JSON"); }
        return build(root, recipe, "file " + recipeFile.getFileName(), name, offline, verify);
    }

    /**
     * From mk8.tools: "kiwi" (its latest version) or "kiwi@1.0.0"; the cache offline. A recipe the
     * registry does not have falls back to the repository's test copy, recipes/<recipe>.json.
     */
    static Path build(Path root, String spec, String name, boolean offline, boolean verify) throws Exception {
        int at = spec.lastIndexOf('@');
        String rname = at < 0 ? spec : spec.substring(0, at), version = at < 0 ? null : spec.substring(at + 1);
        Path copy = root.resolve("recipes").resolve(rname + ".json");
        JsonNode recipe;
        try {
            recipe = RegistryClient.cachedRecipe(rname, version, offline);
        } catch (IllegalArgumentException notThere) {                              // a bad name, or not on mk8.tools
            if (!rname.matches("[a-z0-9][a-z0-9-]{1,62}")) throw new Problem("'" + spec + "' is not a recipe name (e.g. kiwi or kiwi@1.0.0)");
            if (version != null || !Files.isRegularFile(copy))
                throw new Problem("the recipe " + spec + " is not on " + RegistryClient.base + " (jbang mk8 recipes lists them)");
            System.out.println("The recipe " + rname + " is not on " + RegistryClient.base + ": using the repository's copy, recipes/" + rname + ".json");
            return build(root, copy, name, offline, verify);
        } catch (java.io.IOException | IllegalStateException e) {
            if (offline && version == null && Files.isRegularFile(copy)) {
                System.out.println("The recipe " + rname + " is not in the cache: using the repository's copy, recipes/" + rname + ".json");
                return build(root, copy, name, true, verify);
            }
            throw new Problem("could not get the recipe " + spec + ": " + e.getMessage() + (offline ? "" : " (offline? --offline uses the cache)"));
        }
        return build(root, recipe, RegistryClient.base, name, offline, verify);
    }

    /** Steps 1–5. Returns projects/<name>; on any failure nothing is left in projects/. */
    static Path build(Path root, JsonNode recipe, String source, String name, boolean offline, boolean verify) throws Exception {
        if (!Recipe.validName(name)) throw new Problem("the name '" + name + "' must be lowercase letters, digits and dashes (2–49)");
        Path projects = root.resolve("projects"), app = projects.resolve(name), tmp = projects.resolve("_new-" + name);
        if (Files.exists(app)) throw new Problem(root.relativize(app) + " already exists");

        List<String> problems = new ArrayList<>(Recipe.problems(recipe));
        Map<String, String> wanted = Recipe.plugins(recipe, new ArrayList<>());     // its problems are already in the list
        if (!problems.isEmpty()) throw new Problem("the recipe (" + source + ") is not valid:\n  - " + String.join("\n  - ", problems));
        String platform = Plugins.platformVersion(root);
        String gap = Plugins.platformGap(recipe, platform);
        if (gap != null) throw new Problem("the recipe needs " + gap);
        String label = recipe.path("recipe").asText() + "@" + recipe.path("version").asText();
        System.out.println("Recipe " + label + " (" + source + "): " + wanted.size() + " plugins" + (offline ? " (offline: from the cache)" : ""));

        List<Part> parts = fetch(wanted, platform, offline, Set.of(), Set.of());
        String front = recipe.path("frontDoor").asText("");
        if (!front.isEmpty() && parts.stream().noneMatch(p -> p.id().equals(front) && p.type().equals("agent")))
            throw new Problem("the front door '" + front + "' is not an agent of the recipe");

        RegistryClient.deleteTree(tmp);
        try {
            assemble(root, tmp, name, label, source, platform, parts);
            if (verify) verify(root, tmp, parts, front);
            activate(tmp, app);
            return app;
        } catch (Exception e) {
            try { RegistryClient.deleteTree(tmp); } catch (Exception ignored) {}
            throw e instanceof Problem ? e : new Problem(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /**
     * The rename that makes the application exist. On Windows a process of the verification that is
     * still exiting can hold a file of the folder for a moment: the rename is tried again for 30 s.
     */
    static void activate(Path tmp, Path app) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try { Files.move(tmp, app, StandardCopyOption.ATOMIC_MOVE); return; }
            catch (FileSystemException busy) {          // AccessDeniedException among them
                if (attempt >= 15) throw busy;
                Thread.sleep(2_000);
            }
        }
    }

    // ── 2. plugins ────────────────────────────────────────────────────────────

    /** The wanted plugins and what their requires add to the ones already there ({@code installed}, {@code offered}). */
    static List<Part> fetch(Map<String, String> wanted, String platform, boolean offline, Set<String> installed, Set<String> offered) throws Exception {
        List<Part> parts = new ArrayList<>();
        for (var e : wanted.entrySet()) parts.add(part(e.getKey(), e.getValue(), offline, false));

        Set<String> ids = new HashSet<>(wanted.keySet()), caps = new HashSet<>(offered);
        ids.addAll(installed);
        parts.forEach(p -> p.manifest().path("capabilities").forEach(c -> caps.add(c.path("name").asText())));
        List<String> missing = new ArrayList<>();
        Set<String> extra = new LinkedHashSet<>();
        for (Part p : List.copyOf(parts)) {
            var deps = RegistryClient.resolve(p.manifest().path("requires"), p.id(), ids, caps,
                    offline ? x -> null : RegistryClient::detailOrNull,
                    () -> { try { return offline ? KernelEvent.MAPPER.createArrayNode() : RegistryClient.catalog(); }
                            catch (Exception x) { throw new IllegalStateException(x); } },
                    platform);
            missing.addAll(deps.app());
            extra.addAll(deps.fetch());
        }
        if (!missing.isEmpty()) throw new Problem("it cannot work here:\n  - " + String.join("\n  - ", new LinkedHashSet<>(missing)));
        for (String id : extra) {
            JsonNode d = RegistryClient.detail(id);
            parts.add(part(id, d.path("latestVersion").asText(), false, true));
            System.out.println("  + " + id + " (needed by the others)");
        }
        return parts;
    }

    static Part part(String id, String version, boolean offline, boolean dependency) throws Exception {
        byte[] zip;
        try { zip = RegistryClient.cachedBundle(id, version, offline); }
        catch (IllegalArgumentException notThere) { throw new Problem(id + "@" + version + " is not on mk8.tools (" + notThere.getMessage() + ")"); }
        catch (java.io.IOException | SecurityException e) { throw new Problem(id + "@" + version + ": " + e.getMessage()); }
        Path peek = Files.createTempDirectory("mk8new");
        try {
            RegistryClient.unpack(zip, id, peek);
            JsonNode pj = KernelEvent.MAPPER.readTree(peek.resolve("plugin.json").toFile());
            if (!id.equals(pj.path("id").asText()) || !version.equals(pj.path("version").asText()))
                throw new Problem("the package " + id + "@" + version + " holds " + pj.path("id").asText() + "@" + pj.path("version").asText());
            String author = "";
            if (!offline) {
                JsonNode d = RegistryClient.detailOrNull(id);
                if (d != null) author = d.path("author").path("username").asText("");
            }
            System.out.println("  ✓ " + id + "@" + version + (author.isEmpty() ? "" : " by " + author));
            return new Part(id, version, pj.path("type").asText(), RegistryClient.sha256(zip), author, pj, zip, dependency);
        } finally { RegistryClient.deleteTree(peek); }
    }

    // ── 3. assembly ───────────────────────────────────────────────────────────

    static void assemble(Path root, Path tmp, String name, String recipe, String source, String platform, List<Part> parts) throws Exception {
        Path template = root.resolve("launcher/template");
        Files.createDirectories(tmp.resolve("helpers"));
        Files.writeString(tmp.resolve("Start.java"), Files.readString(template.resolve("Start.java")).replace("__APP__", name));
        for (String h : GUARANTEED) Files.copy(template.resolve("helpers/" + h + ".java"), tmp.resolve("helpers/" + h + ".java"));
        for (String d : List.of("agents", "system", "tools", "data", "logs", "mind", "workspace")) Files.createDirectories(tmp.resolve(d));

        ObjectNode meta = KernelEvent.MAPPER.createObjectNode();
        meta.put("name", name);
        meta.put("recipe", recipe);
        meta.put("recipeFrom", source);                                  // mk8.tools, or the recipe file
        meta.put("platform", platform);
        meta.put("created", LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString());
        ObjectNode plugins = meta.putObject("plugins");
        for (Part p : parts) {
            RegistryClient.unpack(p.zip(), p.id(), tmp.resolve(folder(p.type())).resolve(p.id()));
            record(plugins, p);
        }
        Files.writeString(tmp.resolve("app.json"), KernelEvent.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(meta) + "\n");
        System.out.println("Assembled in " + root.relativize(tmp));
    }

    /** Where a plugin came from, in app.json. */
    static void record(ObjectNode plugins, Part p) {
        ObjectNode o = plugins.putObject(p.id());
        o.put("version", p.version());
        o.put("type", p.type());
        if (!p.author().isEmpty()) o.put("author", p.author());
        o.put("sha256", p.sha256());
        o.put("origin", "mk8.tools");
        if (p.dependency()) o.put("dependency", true);
    }

    static String folder(String type) {
        return switch (type) { case "agent" -> "agents"; case "tool" -> "tools"; default -> "system"; };
    }

    // ── 4. verification ───────────────────────────────────────────────────────

    static void verify(Path root, Path app, List<Part> parts, String front) throws Exception {
        System.out.println("Verifying…");
        for (Part p : parts) {
            if (p.type().equals("agent")) continue;
            String main = p.manifest().path("launch").path("command").path(1).asText("");
            compile(app.resolve(folder(p.type())).resolve(p.id()), main, p.id());
        }
        System.out.println("  ✓ every plugin compiles");

        Path state = Files.createTempDirectory("mk8new-");
        Path socket = state.resolve("k.sock");
        Map<String, String> env = new HashMap<>();
        for (String v : INSTANCE_VARS) {
            String leaf = v.substring(4).toLowerCase(Locale.ROOT).replace('_', '-');
            Path p = state.resolve(leaf);
            if (v.endsWith("_DIR")) Files.createDirectories(p);
            env.put(v, p.toString());
        }
        env.put("MK8_SOCKET", socket.toString());
        Process boot = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(Jbang.cmd("jbang",
                    root.resolve("launcher/Boot.java").toString(), "--dev", "--app=" + app.getFileName(), "--no-onboard"))
                    .directory(app.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.to(state.resolve("boot.log").toFile()));
            pb.environment().putAll(env);
            boot = pb.start();

            // Every declared capability must be in the catalog; those of a persistent plugin (and the
            // front door's) must be live — its process connected — before any case is sent to it.
            Set<String> declared = new LinkedHashSet<>(), live = new LinkedHashSet<>();
            for (Part p : parts) {
                boolean persistent = "persistent".equals(p.manifest().path("lifecycle").path("mode").asText()) || p.id().equals(front);
                p.manifest().path("capabilities").forEach(c -> { declared.add(c.path("name").asText()); if (persistent) live.add(c.path("name").asText()); });
            }
            waitForCatalog(socket, declared, live, boot, state);
            System.out.println("  ✓ " + declared.size() + " capabilities registered, " + live.size() + " of them live (the persistent plugins'"
                    + (front.isEmpty() ? "" : ", the front door's: " + front) + ")");

            int n = 0;
            List<String> deferred = new ArrayList<>();
            for (Part p : parts) {
                Path reg = app.resolve(folder(p.type())).resolve(p.id()).resolve("regression.json");
                if (!Files.isRegularFile(reg)) continue;
                for (JsonNode c : KernelEvent.MAPPER.readTree(reg.toFile()).path("cases")) {
                    // Once more after a pause: a case that reaches the internet can meet a slow site,
                    // and 30+ plugins starting at once can slow a first answer.
                    try { runCase(socket, p.id(), c); }
                    catch (Problem first) {
                        Thread.sleep(5_000);
                        try { runCase(socket, p.id(), c); }
                        catch (Problem again) {
                            if (!needsSetup(p.manifest())) throw again;
                            deferred.add(again.getMessage());
                            continue;
                        }
                    }
                    n++;
                }
            }
            System.out.println("  ✓ " + n + " regression cases pass");
            for (String note : setupNotes(app.getFileName().toString().replaceFirst("^_new-", ""), deferred))
                System.out.println(note);
        } finally {
            if (boot != null) ProcessTree.stop(boot, 5_000);
            try { RegistryClient.deleteTree(state); } catch (Exception ignored) {}
            // The boot wrote into the new app's own folders where no instance variable reaches: start clean.
            for (String d : List.of("data", "logs")) { RegistryClient.deleteTree(app.resolve(d)); Files.createDirectories(app.resolve(d)); }
        }
    }

    static void compile(Path dir, String main, String id) throws Exception {
        if (main.isEmpty()) throw new Problem(id + ": plugin.json names no launch file");
        int exit = -1;
        String out = "";
        for (int attempt = 1; attempt <= 2 && exit != 0; attempt++) {
            Process p = new ProcessBuilder(Jbang.cmd("jbang", "build", main)).directory(dir.toFile()).redirectErrorStream(true).start();
            out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            exit = p.waitFor();
        }
        if (exit != 0) {
            String errors = out.lines().filter(l -> l.contains("error:")).limit(5).reduce("", (a, b) -> a + "\n    " + b);
            throw new Problem(id + " does not compile:" + (errors.isEmpty() ? "\n    " + tail(out, 600) : errors));
        }
    }

    /** Until every declared capability is in the catalog and every one in {@code live} is live. */
    static void waitForCatalog(Path socket, Set<String> declared, Set<String> live, Process boot, Path state) throws Exception {
        long deadline = System.currentTimeMillis() + BOOT_TIMEOUT_SEC * 1000L;
        Set<String> missing = new TreeSet<>(declared), notLive = new TreeSet<>(live);
        while (System.currentTimeMillis() < deadline) {
            if (!boot.isAlive()) throw new Problem("the application stopped while starting:\n" + tail(read(state.resolve("boot.log")), 1500));
            if (KernelSocket.isAlive(socket)) {
                KernelClient.Reply r = KernelClient.invoke(socket, "system.capability.list", Map.of(), 5_000);
                if (r != null && r.ok()) {
                    JsonNode list = KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(r.payload()).path("result").asText("[]"));
                    for (JsonNode c : list) {
                        String cap = c.path("capability").asText();
                        missing.remove(cap);
                        if (c.path("live").asBoolean(false)) notLive.remove(cap);
                    }
                    if (missing.isEmpty() && notLive.isEmpty()) return;
                }
            }
            Thread.sleep(2_000);
        }
        throw new Problem("after " + BOOT_TIMEOUT_SEC + "s " + (missing.isEmpty() ? "" : "not registered: " + missing + "; ")
                + (notLive.isEmpty() ? "" : "not running: " + notLive) + "\n" + tail(read(state.resolve("boot.log")), 1500));
    }

    /**
     * A plugin with a setup step (a browser, a bot token, the vault's key…) may need it before its
     * cases can pass, and that step runs in the onboarding, after the assembly: its failing cases
     * are told, not fatal. Every other plugin's case must pass.
     */
    static boolean needsSetup(JsonNode manifest) {
        return manifest.path("setup").isObject();
    }

    /** What the verification says about the cases that wait for their plugin's setup step. */
    static List<String> setupNotes(String app, List<String> deferred) {
        List<String> out = new ArrayList<>();
        for (String d : deferred) out.add("  ⚠ " + d);
        if (!deferred.isEmpty())
            out.add("  ⚠ " + deferred.size() + " case" + (deferred.size() == 1 ? "" : "s")
                    + " of plugins with a setup step did not pass yet: run their setup (jbang mk8 onboard " + app + ")");
        return out;
    }

    /** One regression case, checked the way the plugin installer checks it. */
    static void runCase(Path socket, String id, JsonNode c) throws Exception {
        String cap = c.path("capability").asText();
        int timeout = c.path("timeoutSec").asInt(30);
        boolean error = c.path("error").asBoolean(false);
        String label = id + ": " + cap + " " + c.path("input");
        KernelClient.Reply r = KernelClient.invoke(socket, cap, c.path("input"), timeout * 1000L);
        if (r == null) throw new Problem(label + " — no answer within " + timeout + "s");
        if (error && r.ok()) throw new Problem(label + " — expected a refusal, answered: " + tail(r.payload(), 300));
        if (!error) {
            if (!r.ok()) throw new Problem(label + " — refused: " + tail(r.payload(), 300));
            JsonNode node = KernelEvent.MAPPER.readTree(r.payload());
            JsonNode res = node.has("result") ? node.get("result") : node;
            String text = res.isTextual() ? res.asText().trim() : res.toString().trim();
            if (text.isEmpty() || text.equals("null") || text.equals("{}")) throw new Problem(label + " — empty answer");
        }
        for (JsonNode must : c.path("contains"))
            if (!r.payload().contains(must.asText())) throw new Problem(label + " — the answer lacks \"" + must.asText() + "\": " + tail(r.payload(), 300));
        String matches = c.path("matches").asText("");
        if (!matches.isEmpty() && !java.util.regex.Pattern.compile(matches).matcher(r.payload()).find())
            throw new Problem(label + " — the answer does not match /" + matches + "/: " + tail(r.payload(), 300));
    }

    static String read(Path p) {
        try { return Files.readString(p, StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
    }

    static String tail(String s, int max) {
        return s.length() <= max ? s : "…" + s.substring(s.length() - max);
    }
}
