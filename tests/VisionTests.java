///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/tools/tool-vision/VisionTool.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * VisionTests — tool-vision: a picture in the workspace goes to the model as a data URI with the
 * question (the pantry one by default); the answer is the description. No network: the model call
 * is replaced.
 *
 * Run from the repository root:   jbang tests/VisionTests.java
 */
public class VisionTests {

    static int passed = 0, failed = 0;
    static final List<ObjectNode> sent = new ArrayList<>();
    static boolean existed;

    public static void main(String[] args) throws Exception {
        existed = Files.exists(Workspace.ROOT.resolve(".chat"));
        VisionTool.http = req -> {
            sent.add(req);
            return KernelEvent.MAPPER.readTree("{\"choices\":[{\"message\":{\"content\":\" Uma geladeira.\\n- leite: 1 caixa \"}}],\"usage\":{\"cost\":0.0004}}");
        };
        test("describe: the picture as a data URI, the pantry question by default", VisionTests::describe);
        test("describe: a question of her own; the model's text is the result",   VisionTests::question);
        test("refused: not a picture, empty, missing, outside the workspace",       VisionTests::refusals);
        test("a model with nothing to say is an error",                             VisionTests::empty);
        test("the capability answers on the bus with result / error",                VisionTests::onTheBus);
        Path made = Workspace.ROOT.resolve(".chat");                   // what this suite wrote, nothing else
        if (!existed) try (var w = Files.walk(made)) { w.sorted(java.util.Comparator.reverseOrder()).forEach(x -> x.toFile().delete()); }
        else try (var w = Files.walk(made.resolve("photos-test"))) { w.sorted(java.util.Comparator.reverseOrder()).forEach(x -> x.toFile().delete()); }
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static Path picture(String name, String content) throws Exception {
        Path f = Workspace.ROOT.resolve(".chat/photos-test").resolve(name);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
        return f;
    }

    static String rel(Path f) { return Workspace.ROOT.relativize(f).toString().replace('\\', '/'); }

    static JsonNode payload(String input) throws Exception { return KernelEvent.MAPPER.readTree("{\"input\":" + input + "}"); }

    static void describe() throws Exception {
        sent.clear();
        Path f = picture("despensa.jpg", "jpegbytes");
        String r = VisionTool.describe(VisionTool.image(payload("{}"), rel(f)), "");
        check(r.equals("Uma geladeira.\n- leite: 1 caixa"), "the text, stripped: " + r);
        JsonNode content = sent.get(0).path("messages").get(0).path("content");
        check(sent.get(0).path("model").asText().equals(VisionTool.MODEL), "the configured model");
        String configured = KernelEvent.MAPPER.readTree(Path.of("projects/t-kiwi/tools/tool-vision/plugin.json").toFile())
                .findValue("defaultPrompt").asText();       // the question lives in the plugin's config, not in its code
        check(!configured.isBlank() && content.get(0).path("text").asText().equals(configured), "the configured default question: " + content.get(0));
        check(content.get(1).path("image_url").path("url").asText().equals("data:image/jpeg;base64,anBlZ2J5dGVz"), "the picture: " + content.get(1));
    }

    static void question() throws Exception {
        sent.clear();
        Path f = picture("nota.PNG", "png");
        VisionTool.describe(VisionTool.image(payload("{}"), rel(f)), "  quanto deu a conta?  ");
        JsonNode content = sent.get(0).path("messages").get(0).path("content");
        check(content.get(0).path("text").asText().equals("quanto deu a conta?") && content.get(1).toString().contains("image/png"), "hers: " + content);
    }

    static void refusals() throws Exception {
        check(refused(() -> VisionTool.describe(picture("a.txt", "x"), "")), "not a picture");
        check(refused(() -> VisionTool.describe(picture("vazia.jpg", ""), "")), "empty");
        check(refused(() -> VisionTool.image(payload("{}"), "nao-existe.jpg")), "missing");
        check(refused(() -> VisionTool.image(payload("{}"), "../fora.jpg")), "outside");
        check(refused(() -> VisionTool.image(payload("{}"), Workspace.ROOT.resolve("x.jpg").toString())), "absolute");
        check(refused(() -> VisionTool.image(KernelEvent.MAPPER.readTree("{\"input\":{},\"principal\":{}}"), "x.jpg")), "a conversation of nobody");
    }

    static void empty() throws Exception {
        var keep = VisionTool.http;
        VisionTool.http = req -> KernelEvent.MAPPER.readTree("{\"choices\":[{\"message\":{\"content\":\"\"}}]}");
        try { check(refused(() -> VisionTool.describe(picture("b.jpg", "x"), "")), "no description"); }
        finally { VisionTool.http = keep; }
    }

    static void onTheBus() throws Exception {
        Path f = picture("c.webp", "webp");
        var out = new ByteArrayOutputStream();
        VisionTool.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.tool.vision.describe",
                "{\"name\":\"tool.vision.describe\",\"input\":{\"file\":\"" + rel(f) + "\"}}", "agent", "c1", "s1")), out);
        check(out.toString().contains("capability.result") && out.toString().contains("geladeira"), "result: " + out);
        out.reset();
        VisionTool.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.tool.vision.describe",
                "{\"name\":\"tool.vision.describe\",\"input\":{\"file\":\"x.bmp\"}}", "agent", "c2", "s1")), out);
        check(out.toString().contains("capability.error"), "error: " + out);
    }

    // ── harness ──────────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static boolean refused(Body b) { try { b.run(); return false; } catch (Exception e) { return true; } }

    static void test(String name, Body b) {
        try { b.run(); passed++; System.out.println("PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("FAIL  " + name + " — " + t.getMessage()); }
    }

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
}
