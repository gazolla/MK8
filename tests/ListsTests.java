///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/tools/tool-lists/ListsTool.java

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * ListsTests — tool-lists: a list is listas/<name>.md in the caller's area; alone (no stamp) it is
 * the workspace's, as for a Kiwi of one person.
 *
 * Run from the repository root:   jbang tests/ListsTests.java
 */
public class ListsTests {

    static int passed = 0, failed = 0;
    static Path root;

    public static void main(String[] args) throws Exception {
        test("alone: a list in workspace/listas/, with the date",              ListsTests::alone);
        test("add twice is once; done; bought again opens again; remove",       ListsTests::addDoneRemove);
        test("the file stays Markdown: other lines are kept",                  ListsTests::markdownKept);
        test("show: open first; no list names them all",                       ListsTests::showAndNames);
        test("find: 'onde está o passaporte?' across lists, no accents needed", ListsTests::find);
        test("by person: her home, a space with <space>:, who added it",       ListsTests::byPerson);
        test("by person: not her space, nobody, no escaping the folder",        ListsTests::refusals);
        test("in a group: the space only",                                     ListsTests::inGroup);
        test("two people at once lose no item",                                ListsTests::concurrent);
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void fresh() throws Exception {
        root = Files.createTempDirectory("mk8lists");
        ListsTool.WORKSPACE = Files.createDirectories(root.resolve("workspace"));
        ListsTool.AREAS = root.resolve("areas");
        ListsTool.today = () -> LocalDate.of(2026, 12, 15);
    }

    static final String DONO = "{\"id\":\"dono\",\"name\":\"Gazolla\",\"primary\":true,\"home\":\"dono\",\"areas\":[\"dono\",\"familia\"]}";
    static final String ANA  = "{\"id\":\"ana\",\"name\":\"Ana\",\"home\":\"ana\",\"areas\":[\"ana\",\"familia\"]}";
    static final String ANA_GROUP = "{\"id\":\"ana\",\"name\":\"Ana\",\"home\":\"familia\",\"areas\":[\"familia\"],\"shared\":true}";

    static JsonNode run(String cap, String input, String principal) throws Exception {
        String p = "{\"input\":" + input + (principal == null ? "" : ",\"principal\":" + principal) + "}";
        return KernelEvent.MAPPER.valueToTree(ListsTool.run(cap, KernelEvent.MAPPER.readTree(p)));
    }

    static boolean refused(String cap, String input, String principal) {
        try { run(cap, input, principal); return false; } catch (Exception e) { return true; }
    }

    static void alone() throws Exception {
        fresh();
        JsonNode r = run("lists.add", "{\"list\":\"Compras\",\"items\":[\"leite\",\"pão\"]}", null);
        check(r.path("added").size() == 2 && r.path("open").asInt() == 2, "added: " + r);
        String f = Files.readString(root.resolve("workspace/listas/compras.md"));
        check(f.startsWith("# compras") && f.contains("- [ ] leite — 15/12") && f.contains("- [ ] pão — 15/12"), "the file: " + f);
    }

    static void addDoneRemove() throws Exception {
        fresh();
        run("lists.add", "{\"list\":\"compras\",\"items\":[\"Leite\"]}", null);
        JsonNode r = run("lists.add", "{\"list\":\"compras\",\"items\":[\"leite \"]}", null);
        check(r.path("added").isEmpty() && r.path("alreadyThere").size() == 1 && r.path("open").asInt() == 1, "not twice: " + r);
        r = run("lists.done", "{\"list\":\"compras\",\"items\":[\"LEITE\",\"ovos\"]}", null);
        check(r.path("done").get(0).asText().equals("Leite") && r.path("notFound").get(0).asText().equals("ovos") && r.path("open").asInt() == 0, "done: " + r);
        r = run("lists.add", "{\"list\":\"compras\",\"items\":[\"leite\"]}", null);
        check(r.path("added").size() == 1 && r.path("open").asInt() == 1, "bought again: open again " + r);
        check(Files.readString(root.resolve("workspace/listas/compras.md")).split("leite", -1).length == 2, "one line for it");
        r = run("lists.remove", "{\"list\":\"compras\",\"items\":[\"leite\"]}", null);
        check(r.path("removed").size() == 1 && r.path("open").asInt() == 0, "removed: " + r);
        check(refused("lists.add", "{\"list\":\"compras\",\"items\":[]}", null), "no items: refused");
        check(refused("lists.add", "{\"list\":\" \",\"items\":[\"x\"]}", null), "no list: refused");
    }

    static void markdownKept() throws Exception {
        fresh();
        Path f = Files.createDirectories(root.resolve("workspace/listas")).resolve("cardapio.md");
        Files.writeString(f, "# Cardápio\n\nSegunda: sopa\n- [ ] cenoura\n");
        run("lists.add", "{\"list\":\"cardápio\",\"items\":[\"batata\"]}", null);
        run("lists.done", "{\"list\":\"cardapio\",\"items\":[\"cenoura\"]}", null);
        String s = Files.readString(f);
        check(s.startsWith("# Cardápio\n\nSegunda: sopa\n- [x] cenoura\n- [ ] batata"), "kept: " + s);
    }

    static void showAndNames() throws Exception {
        fresh();
        run("lists.add", "{\"list\":\"compras\",\"items\":[\"leite\",\"pão\",\"café\"]}", null);
        run("lists.done", "{\"list\":\"compras\",\"items\":[\"pão\"]}", null);
        run("lists.add", "{\"list\":\"despensa\",\"items\":[\"arroz\"]}", null);
        JsonNode r = run("lists.show", "{\"list\":\"compras\"}", null);
        check(r.path("open").size() == 2 && r.path("done").size() == 1 && r.path("open").get(0).asText().startsWith("leite"), "show: " + r);
        r = run("lists.show", "{}", null);
        check(r.path("lists").size() == 2 && r.path("lists").get(0).path("list").asText().equals("compras")
                && r.path("lists").get(0).path("open").asInt() == 2, "names: " + r);
        check(refused("lists.show", "{\"list\":\"nada\"}", null), "an unknown list is said so");
    }

    static void find() throws Exception {
        fresh();
        run("lists.add", "{\"list\":\"onde-esta\",\"items\":[\"Passaporte\"],\"note\":\"gaveta do escritório\"}", null);
        run("lists.add", "{\"list\":\"presentes-ana\",\"items\":[\"livro de receitas\"]}", null);
        JsonNode r = run("lists.find", "{\"query\":\"passaporte\"}", null);
        check(r.path("found").size() == 1 && r.path("found").get(0).path("item").asText().contains("gaveta do escritório"), "where: " + r);
        r = run("lists.find", "{\"query\":\"escritorio\"}", null);
        check(r.path("found").size() == 1, "the note counts, without its accent: " + r);
        check(run("lists.find", "{\"query\":\"bicicleta\"}", null).path("found").isEmpty(), "nothing: empty");
    }

    static void byPerson() throws Exception {
        fresh();
        run("lists.add", "{\"list\":\"compras\",\"items\":[\"vinho\"]}", DONO);
        check(Files.readString(root.resolve("workspace/listas/compras.md")).contains("vinho — Gazolla, 15/12"), "the primary's home is the workspace");
        run("lists.add", "{\"list\":\"compras\",\"items\":[\"esmalte\"]}", ANA);
        check(Files.readString(root.resolve("areas/ana/listas/compras.md")).contains("esmalte — Ana, 15/12"), "Ana's own");
        JsonNode r = run("lists.add", "{\"list\":\"familia:compras\",\"items\":[\"leite\"]}", ANA);
        check(r.path("list").asText().equals("familia:compras"), "named with its space: " + r);
        check(Files.readString(root.resolve("areas/familia/listas/compras.md")).contains("leite — Ana, 15/12"), "the family's, by Ana");
        r = run("lists.show", "{\"list\":\"familia:compras\"}", DONO);
        check(r.path("open").get(0).asText().startsWith("leite — Ana"), "the admin sees who added it: " + r);
        r = run("lists.show", "{}", ANA);
        check(r.path("lists").toString().contains("\"compras\"") && r.path("lists").toString().contains("familia:compras")
                && !r.path("lists").toString().contains("vinho"), "her lists and the space's: " + r);
        r = run("lists.find", "{\"query\":\"vinho\"}", ANA);
        check(r.path("found").isEmpty(), "never the owner's: " + r);
    }

    static void refusals() throws Exception {
        fresh();
        check(refused("lists.add", "{\"list\":\"obra:compras\",\"items\":[\"cimento\"]}", ANA), "not her space");
        check(refused("lists.show", "{}", "{}"), "a conversation of nobody: no lists");
        check(refused("lists.find", "{\"query\":\"x\"}", "{}"), "nor finds");
        run("lists.add", "{\"list\":\"../../x\",\"items\":[\"y\"]}", ANA);
        check(Files.exists(root.resolve("areas/ana/listas/x.md")), "a name is only a name");
    }

    static void inGroup() throws Exception {
        fresh();
        run("lists.add", "{\"list\":\"compras\",\"items\":[\"esmalte\"]}", ANA);
        JsonNode r = run("lists.add", "{\"list\":\"compras\",\"items\":[\"leite\"]}", ANA_GROUP);
        check(r.path("list").asText().equals("compras") && Files.readString(root.resolve("areas/familia/listas/compras.md")).contains("leite — Ana"),
                "'compras' in the group is the family's: " + r);
        check(run("lists.find", "{\"query\":\"esmalte\"}", ANA_GROUP).path("found").isEmpty(), "her own list is not reached there");
        check(refused("lists.show", "{\"list\":\"ana:compras\"}", ANA_GROUP), "not by naming it");
    }

    static void concurrent() throws Exception {
        fresh();
        var pool = Executors.newFixedThreadPool(8);
        List<java.util.concurrent.Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            int n = i;
            fs.add(pool.submit(() -> run("lists.add", "{\"list\":\"familia:compras\",\"items\":[\"item " + n + "\"]}", n % 2 == 0 ? ANA : DONO)));
        }
        for (var f : fs) f.get();
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        JsonNode r = run("lists.show", "{\"list\":\"familia:compras\"}", ANA);
        check(r.path("open").size() == 40, "40 items: " + r.path("open").size());
    }

    // ── harness ──────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try { b.run(); passed++; System.out.println("PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("FAIL  " + name + " — " + t.getMessage()); }
    }

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
}
