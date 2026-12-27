// Shared launcher file — included via //SOURCES by Boot.java, Builder.java and tests/BuilderTests.java. No JBang header.

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.core.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;

/**
 * Overrides — what the owner changed in the installed plugins, in {@code <app>/config/<plugin>.json}:
 * for each field of plugin.json, the author's value and the chosen one. The chosen value is written
 * in the plugin's own plugin.json, which is what runs.
 *
 * An update brings the author's plugin.json back: the choice is then lost, until the owner reapplies
 * it. Nothing here does that alone — the evolver takes a bad update back only while the plugin is
 * exactly what the update installed.
 *
 *   {"plugin.json": {"/llm/model": {"original": "a", "chosen": "b"}}}        (no "original": the author has no such field)
 */
final class Overrides {

    private Overrides() {}

    /** One changed field: the author's value, the chosen one and the one in plugin.json now (null: none). */
    record Change(String field, JsonNode original, JsonNode chosen, JsonNode now) {
        /** An update put another value in its place. */
        boolean lost() { return !chosen.equals(now); }
    }

    static List<Change> of(Path app, Plugins.Local p) throws Exception {
        Path file = file(app, p);
        List<Change> out = new ArrayList<>();
        if (Files.isRegularFile(file))
            KernelEvent.MAPPER.readTree(file.toFile()).path("plugin.json").properties().forEach(f -> out.add(
                    new Change(f.getKey(), f.getValue().get("original"), f.getValue().path("chosen"), value(p.manifest(), f.getKey()))));
        return out;
    }

    /** Changes these fields; one that already has the value is left as it is, and the author's own value is no change. */
    static void set(Path app, Plugins.Local shown, Map<String, JsonNode> values) throws Exception {
        Plugins.Local p = now(app, shown);
        Map<String, Change> all = new LinkedHashMap<>();
        for (Change c : of(app, p)) all.put(c.field(), c);
        ObjectNode manifest = p.manifest().deepCopy();
        values.forEach((field, value) -> {
            JsonNode now = value(manifest, field);
            if (value.equals(now)) return;
            Change before = all.get(field);
            JsonNode original = before == null || before.lost() ? now : before.original();
            put(manifest, field, value);
            if (value.equals(original)) all.remove(field);
            else all.put(field, new Change(field, original, value, value));
        });
        write(app, p, manifest, all.values());
    }

    /** Writes the lost choices again, over the values the update brought. */
    static void reapply(Path app, Plugins.Local shown) throws Exception {
        Plugins.Local p = now(app, shown);
        Map<String, JsonNode> lost = new LinkedHashMap<>();
        for (Change c : of(app, p)) if (c.lost()) lost.put(c.field(), c.chosen());
        set(app, p, lost);
    }

    /** Back to the author's values; a lost choice already is, and is forgotten. */
    static void restore(Path app, Plugins.Local shown) throws Exception {
        Plugins.Local p = now(app, shown);
        ObjectNode manifest = p.manifest().deepCopy();
        for (Change c : of(app, p)) if (!c.lost()) put(manifest, c.field(), c.original());
        write(app, p, manifest, List.of());
    }

    /** The plugins that lost a choice to an update, with the fields: "writer" → ["llm.model"]. */
    static Map<String, List<String>> lost(Path app) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Plugins.Local p : Plugins.installed(app))
            try {
                List<String> fields = of(app, p).stream().filter(Change::lost).map(c -> c.field().substring(1).replace('/', '.')).toList();
                if (!fields.isEmpty()) out.put(p.id(), fields);
            } catch (Exception unreadable) { System.err.println("could not read " + file(app, p) + ": " + unreadable.getMessage()); }
        return out;
    }

    // ── Files ────────────────────────────────────────────────────────────────

    private static Path file(Path app, Plugins.Local p) { return app.resolve("config").resolve(p.id() + ".json"); }

    /** The plugin as it is on disk: a running application may have updated it since the window read it. */
    private static Plugins.Local now(Path app, Plugins.Local shown) {
        Plugins.Local p = Plugins.find(app, shown.id());
        if (p == null) throw new IllegalStateException(shown.id() + " is no longer installed");
        return p;
    }

    private static JsonNode value(JsonNode manifest, String field) {
        JsonNode n = manifest.at(field);
        return n.isMissingNode() ? null : n;
    }

    private static void put(ObjectNode manifest, String field, JsonNode value) {
        JsonPointer at = JsonPointer.compile(field);
        ObjectNode parent = manifest.withObject(at.head());
        String name = at.last().getMatchingProperty();
        if (value == null) parent.remove(name); else parent.set(name, value);
    }

    /** The record first: if it stops between the two files, the choice shows as lost, to be reapplied. */
    private static void write(Path app, Plugins.Local p, ObjectNode manifest, Collection<Change> changes) throws Exception {
        ObjectNode record = KernelEvent.MAPPER.createObjectNode(), fields = record.putObject("plugin.json");
        for (Change c : changes) {
            ObjectNode n = fields.putObject(c.field());
            if (c.original() != null) n.set("original", c.original());
            n.set("chosen", c.chosen());
        }
        if (!fields.isEmpty()) replace(file(app, p), record);
        if (!manifest.equals(p.manifest())) replace(p.dir().resolve("plugin.json"), manifest);
        if (fields.isEmpty()) Files.deleteIfExists(file(app, p));
    }

    private static final ObjectWriter PRETTY = KernelEvent.MAPPER.writer(new DefaultPrettyPrinter()
            .withSeparators(Separators.createDefaultInstance().withObjectFieldValueSpacing(Separators.Spacing.AFTER)));

    private static void replace(Path file, JsonNode json) throws Exception {
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), ".", ".tmp");
        try {
            Files.writeString(tmp, PRETTY.writeValueAsString(json) + "\n");
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
}
