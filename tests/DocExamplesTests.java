///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES ../projects/Kiwi/system/plugin-installer/PluginInstallerTool.java

import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * DocExamplesTests — the plugins in docs/examples/ are the code the manuals show. Each one is
 * copied to where a reader would put it (projects/Kiwi/<tools|system|agents>/_docx-<name>/ —
 * "_" keeps it out of the kernel scan), built, and — when it has a regression.json — run on an
 * isolated kernel by the installer's own gate. Examples that call an LLM are skipped when
 * OPENROUTER_API_KEY is not set; examples that need other capabilities are build-only.
 * It also checks that both Plugin Manuals (docs/en, docs/pt) show every example file verbatim,
 * and that every relative link in the documentation points to an existing file and heading.
 *
 * Run from the repository root:   jbang tests/DocExamplesTests.java
 */
public class DocExamplesTests {

    static final Path ROOT = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    static final Path KIWI = ROOT.resolve("projects/Kiwi");
    static int passed = 0, failed = 0, skipped = 0;

    public static void main(String[] args) throws Exception {
        List<Path> examples;
        try (Stream<Path> s = Files.list(ROOT.resolve("docs/examples/tools"));
             Stream<Path> t = Files.list(ROOT.resolve("docs/examples/system"));
             Stream<Path> u = Files.list(ROOT.resolve("docs/examples/agents"))) {
            examples = Stream.of(s, t, u).flatMap(x -> x).filter(Files::isDirectory).sorted().toList();
        }
        for (Path ex : examples) check(ex);
        manualsShowExamples(examples);
        linksResolve();
        System.out.println("\n" + passed + " passed, " + failed + " failed, " + skipped + " skipped");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void check(Path example) throws Exception {
        String kind = example.getParent().getFileName().toString();          // tools | system | agents
        String name = kind + "/" + example.getFileName();
        Path dest = KIWI.resolve(kind).resolve("_docx-" + example.getFileName());
        try {
            var pj = KernelEvent.MAPPER.readTree(Files.readString(example.resolve("plugin.json")));
            PluginInstallerTool.parseAndValidatePluginJson(pj.toString());
            if ("agents".equals(kind)) {
                if (!Files.isRegularFile(example.resolve("persona.md"))) throw new AssertionError("agent without persona.md");
                pass(name + " (config valid)");
                return;
            }
            PluginInstallerTool.deleteDirectory(dest);
            PluginInstallerTool.copyDir(example, dest);
            String javaFile = null;
            for (var c : pj.path("launch").path("command")) if (c.asText().endsWith(".java")) javaFile = c.asText();
            PluginInstallerTool.prebuild(dest, javaFile, null);
            var cases = PluginInstallerTool.loadSuite(dest);
            boolean usesLlm = pj.has("llm");
            if (cases.isEmpty()) { pass(name + " (builds; no regression cases)"); return; }
            if (usesLlm && isBlank(System.getenv(pj.path("llm").path("apiKeyEnv").asText("OPENROUTER_API_KEY")))) {
                skipped++; System.out.println("  SKIP  " + name + " (builds; LLM key not set)"); return;
            }
            String r = PluginInstallerTool.smokeGate(ROOT, dest, pj, null, cases, cases.size(), null);
            pass(name + " — " + r);
        } catch (Throwable t) {
            failed++; System.out.println("  FAIL  " + name + " → " + t.getMessage());
        } finally {
            PluginInstallerTool.deleteDirectory(dest);
        }
    }

    // ── The manuals show the tested files ─────────────────────────────────────

    static String unix(String s) { return s.replace("\r\n", "\n"); }

    static void manualsShowExamples(List<Path> examples) throws Exception {
        for (String lang : List.of("en", "pt")) {
            String manual = unix(Files.readString(ROOT.resolve("docs/" + lang + "/PLUGIN_MANUAL.md")));
            List<String> missing = new ArrayList<>();
            for (Path ex : examples)
                try (Stream<Path> files = Files.list(ex)) {
                    for (Path f : files.filter(Files::isRegularFile).sorted().toList())
                        if (!manual.contains(unix(Files.readString(f)).stripTrailing()))
                            missing.add(ROOT.relativize(f).toString().replace('\\', '/'));
                }
            if (missing.isEmpty()) pass("docs/" + lang + "/PLUGIN_MANUAL.md shows every example file verbatim");
            else { failed++; System.out.println("  FAIL  docs/" + lang + "/PLUGIN_MANUAL.md differs from " + missing); }
        }
    }

    // ── Links ─────────────────────────────────────────────────────────────────

    static final Pattern LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");
    /** A fenced code block: fences open and close at the start of a line, as Markdown requires. */
    static final Pattern CODE = Pattern.compile("(?ms)^[ \\t]*```.*?^[ \\t]*```");

    static void linksResolve() throws Exception {
        List<Path> docs = new ArrayList<>(List.of(ROOT.resolve("README.md"), ROOT.resolve("CONTRIBUTING.md"),
                KIWI.resolve("README.md"), ROOT.resolve("launcher/README.md")));
        try (Stream<Path> w = Files.walk(ROOT.resolve("docs"))) { w.filter(p -> p.toString().endsWith(".md")).forEach(docs::add); }
        List<String> broken = new ArrayList<>();
        int count = 0;
        for (Path doc : docs) {
            String text = CODE.matcher(Files.readString(doc)).replaceAll("");    // links inside code blocks are examples
            var m = LINK.matcher(text);
            while (m.find()) {
                String target = m.group(1);
                if (target.matches("^[a-z]+:.*")) continue;                          // http:, https:, mailto:
                count++;
                int hash = target.indexOf('#');
                String file = hash >= 0 ? target.substring(0, hash) : target;
                String anchor = hash >= 0 ? target.substring(hash + 1) : null;
                Path dest = file.isEmpty() ? doc : doc.getParent().resolve(file).normalize();
                if (!Files.exists(dest)) { broken.add(ROOT.relativize(doc) + " → " + target + " (no file)"); continue; }
                if (anchor != null && dest.toString().endsWith(".md") && !anchors(dest).contains(anchor))
                    broken.add(ROOT.relativize(doc) + " → " + target + " (no heading)");
            }
        }
        if (broken.isEmpty()) pass(count + " relative links in " + docs.size() + " documents resolve");
        else { failed++; System.out.println("  FAIL  broken links:"); broken.forEach(b -> System.out.println("          " + b)); }
    }

    /** GitHub's heading anchors: lower case, punctuation dropped (letters of any script kept), spaces → "-". */
    static Set<String> anchors(Path md) throws Exception {
        Set<String> out = new HashSet<>();
        String text = CODE.matcher(Files.readString(md)).replaceAll("");
        for (String line : text.split("\\R")) {
            if (!line.startsWith("#")) continue;
            String h = line.replaceFirst("^#+\\s*", "").replace("`", "").toLowerCase(Locale.ROOT);
            out.add(h.replaceAll("[^\\p{L}\\p{N}\\s_-]", "").replace(' ', '-'));
        }
        return out;
    }

    static boolean isBlank(String s) { return s == null || s.isBlank(); }
    static void pass(String what) { passed++; System.out.println("  PASS  " + what); }
}
