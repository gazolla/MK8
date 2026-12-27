// Shared launcher file — included via //SOURCES by Builder.java and tests/BuilderTests.java. No JBang header.

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;

/**
 * PluginSwap — installs, updates and removes a plugin of an application that is stopped (a running
 * one does it itself, by its plugin-installer).
 *
 * The package comes from mk8.tools the way `jbang mk8 new` gets it (New.fetch: SHA-256 checked, with
 * what its requires add). It is compiled and tested in a copy of the application, booted isolated
 * (New.verify), without the application's .env, data and memory: a copy never answers the owner's
 * chats. Only then the folders are exchanged and app.json is written — all or nothing. The plugin's
 * data and the owner's choices (config/) stay, also when it is removed.
 */
final class PluginSwap {

    private PluginSwap() {}

    static final boolean PQ_TLS = PqTls.enable();              // before RegistryClient makes its HttpClient
    /** What the copy goes without: the owner's data, and names starting with "." (.env) or "_" (left by a swap). */
    private static final Set<String> NOT_COPIED = Set.of("data", "logs", "mind", "workspace", "config");

    static JsonNode catalog() throws Exception { return RegistryClient.catalog(); }

    /**
     * Installs the latest version of a plugin, or updates the one installed. {@code testing} is run
     * when the download is done and the tests start. Returns the ids that were installed or updated.
     */
    static List<String> install(Path root, Path app, String id, Runnable testing, boolean verify) throws Exception {
        stopped();
        ObjectNode meta = meta(app);
        List<Plugins.Local> others = new ArrayList<>(Plugins.installed(app));
        Plugins.Local old = Plugins.find(app, id);
        others.removeIf(p -> p.id().equals(id));
        String version = RegistryClient.detail(id).path("latestVersion").asText("");
        if (old != null && Plugins.compareVersions(version, old.version()) <= 0) throw new BuilderModel.Refused("latest", id);

        Set<String> ids = new HashSet<>(), capabilities = new HashSet<>();
        for (Plugins.Local p : others) {
            ids.add(p.id());
            p.manifest().path("capabilities").forEach(c -> capabilities.add(c.path("name").asText()));
        }
        List<New.Part> parts = New.fetch(Map.of(id, version), Plugins.platformVersion(root), false, ids, capabilities);
        List<JsonNode> kept = others.stream().map(Plugins.Local::manifest).toList(), after = new ArrayList<>(kept);
        parts.forEach(p -> after.add(p.manifest()));
        needed(app, after);
        accounts(parts, after);
        List<Plugins.Local> gone = old == null ? List.of() : List.of(old);
        for (New.Part p : parts)
            if (Files.exists(place(app, p)) && gone.stream().noneMatch(g -> g.dir().equals(place(app, p))))
                throw new New.Problem("the folder " + app.relativize(place(app, p)) + " is already there, and is not this plugin");

        testing.run();
        if (verify) verify(root, app, parts, gone);
        stopped();                                             // the tests take minutes: it may have been started meanwhile
        swap(app, parts, gone, meta);
        return parts.stream().map(New.Part::id).toList();
    }

    /** Removes a plugin nothing else requires; never one of the application's core. */
    static void remove(Path app, String id) throws Exception {
        stopped();
        Plugins.Local p = Plugins.find(app, id);
        if (p == null) throw new New.Problem(id + " is not installed");
        if (p.core()) throw new BuilderModel.Refused("core", id);
        needed(app, Plugins.installed(app).stream().filter(o -> !o.id().equals(id)).map(Plugins.Local::manifest).toList());
        swap(app, List.of(), List.of(p), meta(app));
    }

    // ── Checks ───────────────────────────────────────────────────────────────

    private static void stopped() throws BuilderModel.Refused {
        if (KernelSocket.isAlive(Path.of(KernelSocket.PATH))) throw new BuilderModel.Refused("running");
    }

    /** Refused when, with these plugins, one would be left without a plugin or capability it requires and has today. */
    private static void needed(Path app, List<JsonNode> after) throws BuilderModel.Refused {
        Set<String> lacking = lacking(after);
        lacking.removeAll(lacking(Plugins.installed(app).stream().map(Plugins.Local::manifest).toList()));
        if (!lacking.isEmpty()) throw new BuilderModel.Refused("needed", String.join(", ", lacking));
    }

    /** "assistant → context.status": what each one requires and none of them offers. */
    private static Set<String> lacking(List<JsonNode> manifests) {
        Set<String> have = new HashSet<>(), out = new TreeSet<>();
        for (JsonNode m : manifests) {
            have.add(m.path("id").asText());
            m.path("capabilities").forEach(c -> have.add(c.path("name").asText()));
        }
        for (JsonNode m : manifests)
            for (String kind : List.of("plugins", "capabilities"))
                for (JsonNode n : m.path("requires").path(kind))
                    if (!have.contains(n.asText())) out.add(m.path("id").asText() + " → " + n.asText());
        return out;
    }

    /** A key is one account for every plugin (the plugin-installer's rule): else one would read another person's. */
    private static void accounts(List<New.Part> parts, List<JsonNode> all) throws BuilderModel.Refused {
        for (New.Part p : parts)
            for (JsonNode s : p.manifest().path("secrets"))
                for (JsonNode other : all)
                    for (JsonNode o : other.path("secrets"))
                        if (o.path("key").equals(s.path("key")) && !account(o).equals(account(s)))
                            throw new BuilderModel.Refused("account", s.path("key").asText() + ": " + p.id() + ", " + other.path("id").asText());
    }

    private static String account(JsonNode secret) {
        return secret.path("account").isEmpty() ? "[\"casa\"]" : secret.path("account").toString().toLowerCase(Locale.ROOT);
    }

    private static void verify(Path root, Path app, List<New.Part> parts, List<Plugins.Local> gone) throws Exception {
        Path copy = root.resolve("projects").resolve("_new-" + app.getFileName());        // same depth: //SOURCES resolve
        RegistryClient.deleteTree(copy);
        try {
            try (var all = Files.walk(app)) {
                for (Path f : all.filter(f -> copied(app.relativize(f))).toList())
                    if (Files.isDirectory(f)) Files.createDirectories(copy.resolve(app.relativize(f).toString()));
                    else Files.copy(f, copy.resolve(app.relativize(f).toString()));
            }
            for (Plugins.Local g : gone) RegistryClient.deleteTree(copy.resolve(app.relativize(g.dir()).toString()));
            for (New.Part p : parts) RegistryClient.unpack(p.zip(), p.id(), place(copy, p));
            New.verify(root, copy, parts, "");
        } finally {
            for (int attempt = 1; ; attempt++)                  // a process that is still exiting can hold a file for a moment
                try { RegistryClient.deleteTree(copy); break; }
                catch (java.io.IOException busy) { if (attempt == 15) break; Thread.sleep(1_000); }
        }
    }

    private static boolean copied(Path relative) {
        if (NOT_COPIED.contains(relative.getName(0).toString())) return false;
        for (Path part : relative) if (part.toString().matches("[._].+")) return false;
        return true;
    }

    // ── The exchange ─────────────────────────────────────────────────────────

    private static Path place(Path app, New.Part p) { return app.resolve(New.folder(p.type())).resolve(p.id()); }

    private static ObjectNode meta(Path app) throws Exception {
        Path file = app.resolve("app.json");
        return Files.isRegularFile(file) ? (ObjectNode) KernelEvent.MAPPER.readTree(file.toFile())
                : KernelEvent.MAPPER.createObjectNode().put("name", app.getFileName().toString());
    }

    /** The old folders aside, the new ones in their place, app.json; any failure undoes what was done. */
    private static void swap(Path app, List<New.Part> parts, List<Plugins.Local> gone, ObjectNode meta) throws Exception {
        String stamp = "-" + System.currentTimeMillis();
        Map<Path, Path> fresh = new LinkedHashMap<>();
        Deque<Path[]> done = new ArrayDeque<>();
        List<Path> aside = new ArrayList<>();
        try {
            for (New.Part p : parts) {
                Path staged = place(app, p).resolveSibling("_new-" + p.id() + stamp);
                fresh.put(staged, place(app, p));
                RegistryClient.unpack(p.zip(), p.id(), staged);
            }
            for (Plugins.Local g : gone) {
                aside.add(g.dir().resolveSibling("_old-" + g.id() + stamp));
                move(g.dir(), aside.getLast(), done);
            }
            for (var f : fresh.entrySet()) move(f.getKey(), f.getValue(), done);
            ObjectNode plugins = meta.withObjectProperty("plugins");
            for (Plugins.Local g : gone) plugins.remove(g.id());
            for (New.Part p : parts) New.record(plugins, p);
            Overrides.replace(app.resolve("app.json"), Overrides.pretty(meta));
        } catch (Exception e) {
            for (Path[] m : done) New.activate(m[1], m[0]);        // the last one first
            throw e;
        } finally {
            for (Path staged : fresh.keySet()) discard(staged);
        }
        aside.forEach(PluginSwap::discard);
    }

    private static void move(Path from, Path to, Deque<Path[]> done) throws Exception {
        New.activate(from, to);
        done.push(new Path[] {from, to});
    }

    /** What stays behind has a name starting with "_": no scan takes it for a plugin. */
    private static void discard(Path dir) {
        try { RegistryClient.deleteTree(dir); }
        catch (java.io.IOException held) { System.err.println("could not delete " + dir + ": " + held.getMessage()); }
    }
}
