///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../projects/t-kiwi/system/console/Channel.java
//SOURCES ../projects/t-kiwi/system/workflow/WorkflowEngine.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * FamilyTests — the multi-person (family/team) mode, docs/kiwi/family-design.md §4.
 *
 * Run from the repository root:   jbang tests/Setup.java   then   jbang tests/FamilyTests.java
 *
 * Two kinds of test:
 *  - V0 (must pass, in every phase): one person — today's owner — sees exactly what she sees today.
 *    It checks only what the person can observe: the messages shown and where, the session of her
 *    conversation, the name of a captured key. Decision 14: no phase may change it.
 *  - V1–V23 (leaks): written before the code that closes them. Each one either probes today's code
 *    and shows the leak (XFAIL), or is still PENDING because what it needs does not exist yet
 *    (people, spaces, roles). An XFAIL that starts passing is reported as XPASS: the phase that
 *    closed it turns it into a plain test. Neither XFAIL nor PENDING fails the run; only V0 does.
 *
 * The channel is the shared contract (console/telegram/discord carry identical copies of Channel.java).
 */
public class FamilyTests {

    static int passed = 0, failed = 0, xfail = 0, xpass = 0, pending = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("V0 — one person, as today (must pass)");
        test("V0a conversation: her session, /reset keeps her conversation",      FamilyTests::v0Session);
        test("V0b owner.notify and system.error reach her",                        FamilyTests::v0Notices);
        test("V0c a captured key keeps its plain name (no @ suffix), redacted",    FamilyTests::v0SecretName);
        test("V0d send: to her session or to her conversations",                   FamilyTests::v0Send);
        test("V0e a routine she saves runs on schedule as before",                 FamilyTests::v0Routine);

        System.out.println("\nLeaks — expected to fail until their phase closes them");
        leak("V1  (F1) a goal note 📌 of the admin reaches only the admin",      FamilyTests::v1OwnerNoteToAll);
        leak("V2  (F1) a system incident ⚠️ reaches only the admin",              FamilyTests::v2SystemErrorToAll);
        pending("V3  (F1) a member's \"aprovo\" on a house approval is refused",   "no roles yet");
        leak("V4  (F1) send to another person's session is refused",              FamilyTests::v4SendToOther);
        pending("V5  (F1) space.notify to someone with no shared space is refused", "space.notify does not exist");
        pending("V6  (F1) person.list hides a space from a non-member",            "person.list does not exist");
        leak("V7  (F1) a removed person is refused at once, without restart",     FamilyTests::v7RemovalNeedsRestart);
        pending("V8  (F1) after /reset she is still the same person",              "People.resolve does not exist");
        pending("V9  (F1) a member's preference changes only her profile",         "one User.md for everybody");
        pending("V10 (F1) plugins know who is who with context stopped",           "People.java does not exist");
        leak("V-bg (F2) a routine runs as the person who created it",            FamilyTests::vbgRoutineHasNoPerson);
        pending("V11 (F2) nothing of Pedro in Ana's context",                      "one mind/ and one journal for everybody");
        pending("V12 (F2) Ana sees only the files of her spaces",                  "one workspace/ for everybody");
        pending("V13 (F2) a non-member's file request is refused",                 "no spaces yet");
        pending("V14 (F2) Ana's reminder reaches only Ana",                        "routines have no person");
        pending("V15 (F2) dashboard/log: metadata yes, text no",                   "dashboard shows every text");
        pending("V16 (F2) Pedro's calendar never reaches Ana's context",           "no per-person accounts");
        pending("V17 (F2) an invite code used twice / expired is refused",         "person.invite does not exist");
        pending("V23 (F2) a journal search never returns another space's entry",   "memory.db has no space");
        pending("V22 (F3) nothing personal in the family group",                   "a group is one shared session");
        pending("V18 (F5) e-mail needs her own account, never the house's",         "vault has one key per name");
        pending("V19 (F5) \"minhas conexões\" shows only her services",             "no onboarding yet");
        pending("V20 (F5) KEY@pedro asked in Ana's session is refused",            "vault resolves no suffix");
        pending("V21 (F5) undeclared key / conflicting account refused",           "vault does not check declared keys");

        System.out.println("\n" + passed + " passed, " + failed + " failed — leaks: " + xfail + " xfail, "
                + xpass + " xpass, " + pending + " pending");
        if (xpass > 0) System.out.println("An XPASS means a phase closed a leak: make it a plain test.");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── V0: one person ──────────────────────────────────────────────────────────

    static void v0Session() throws Exception {
        var ch = channel("42");
        ch.inbound("42", "42", "olá", null);
        check(published().get(0).path("sessionId").asText().equals("tg-42"), "her session: " + published());
        String before = ch.session("42");
        ch.inbound("42", "42", "/reset", null);
        String after = ch.session("42");
        check(!after.equals(before) && after.startsWith("tg-42-") && "42".equals(ch.conversation(after)),
                "a new session of the same conversation: " + after);
    }

    static void v0Notices() throws Exception {
        var ch = channel("42");
        ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"steward pede aprovação\"}", "budget"));
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"MCP\",\"message\":\"down\"}", "kernel"));
        check(rec.shown.equals(List.of("text:42:🔔 steward pede aprovação", "text:42:⚠️ MCP: down")), "shown: " + rec.shown);
    }

    static void v0SecretName() throws Exception {
        var ch = channel("42");
        ch.session("42");
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"tg-42\",\"key\":\"EMAIL_SMTP_PASSWORD\",\"prompt\":\"Senha:\"}", "vault"));
        ch.inbound("42", "42", "s3cr3t", 7);
        JsonNode set = payload(published().get(0));
        check(set.path("name").asText().equals("secret.set")
                && set.path("input").path("key").asText().equals("EMAIL_SMTP_PASSWORD"), "plain key name: " + set);
        check(rec.shown.contains("redact:42:7"), "the message with the value is erased: " + rec.shown);
    }

    static void v0Send() throws Exception {
        var ch = channel("42");
        ch.session("42");
        check(ch.send("oi", "tg-42").equals("sent") && rec.last().equals("text:42:oi"), "to her session");
        check(ch.send("todos", null).equals("sent to 1 conversation(s)"), "to her conversations");
    }

    static void v0Routine() throws Exception {
        var bus = freshEngine();
        handleWf("capability.system.workflow.routine.save",
                "{\"name\":\"resumo\",\"everyHours\":1,\"dag\":{\"tasks\":[{\"id\":\"t\",\"capability\":\"tool.x\"}]}}",
                "assistant", "save", bus);
        check(result(bus, "save").path("saved").asText().equals("resumo"), "saved: " + events(bus));
        var due = WorkflowEngine.runDue(bus);
        check(due.contains("resumo") && invokes(bus).size() == 1, "ran once when due: " + due);
    }

    // ── Leaks ───────────────────────────────────────────────────────────────────

    /** Two allowed users (admin 42, member 77): an owner note should reach 42 only. */
    static boolean v1OwnerNoteToAll() throws Exception {
        var ch = channel("42,77");
        ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"📌 #1 nota do objetivo\"}", "context"));
        return rec.shown.equals(List.of("text:42:🔔 📌 #1 nota do objetivo"));
    }

    static boolean v2SystemErrorToAll() throws Exception {
        var ch = channel("42,77");
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"MCP\",\"message\":\"down\"}", "kernel"));
        return rec.shown.equals(List.of("text:42:⚠️ MCP: down"));
    }

    /** A turn of 42 asks the channel to send to 77's session: today the channel cannot tell who asks. */
    static boolean v4SendToOther() throws Exception {
        var ch = channel("42,77");
        ch.session("42");
        ch.session("77");
        try { ch.send("mensagem forjada", "tg-77"); } catch (IllegalArgumentException e) { return true; }
        return !rec.shown.contains("text:77:mensagem forjada");
    }

    /** The allow-list is fixed when the channel is built: removing someone needs a restart. */
    static boolean v7RemovalNeedsRestart() throws Exception {
        var ch = channel("42,77");
        try { ch.allowedUsers.remove("77"); } catch (UnsupportedOperationException e) { /* immutable */ }
        return !ch.allowed("77");
    }

    /** A routine saved in 42's conversation runs with no session: no person to resolve. */
    static boolean vbgRoutineHasNoPerson() throws Exception {
        var bus = freshEngine();
        handleWf("capability.system.workflow.routine.save",
                "{\"name\":\"lembrete\",\"everyHours\":1,\"dag\":{\"tasks\":[{\"id\":\"t\",\"capability\":\"tool.x\"}]}}",
                "assistant", "save", bus);
        WorkflowEngine.runDue(bus);
        var inv = invokes(bus);
        return !inv.isEmpty() && inv.get(0).path("sessionId").asText().startsWith("tg-42");
    }

    // ── Channel driving ─────────────────────────────────────────────────────────

    static final class Rec implements Channel.Surface {
        final List<String> shown = java.util.Collections.synchronizedList(new ArrayList<>());
        @Override public void text(String c, String t)     { shown.add("text:" + c + ":" + t); }
        @Override public void thinking(String c, String s) { shown.add("thinking:" + c + ":" + s); }
        @Override public void response(String c, String t) { shown.add("response:" + c + ":" + t); }
        @Override public void typing(String c, String t)   { shown.add("typing:" + c + ":" + t); }
        @Override public void file(String c, Path f)       { shown.add("file:" + c + ":" + f.getFileName()); }
        @Override public void redact(String c, Object r)   { shown.add("redact:" + c + ":" + r); }
        @Override public void idle(String c)               { shown.add("idle:" + c); }
        @Override public void voice(String c, Path f)      { shown.add("voice:" + c + ":" + f.getFileName()); }
        String last() { return shown.isEmpty() ? "" : shown.get(shown.size() - 1); }
    }

    static Rec rec;
    static ByteArrayOutputStream bus;

    static Channel channel(String allowed) {
        rec = new Rec();
        bus = new ByteArrayOutputStream();
        return new Channel("telegram", "tg", allowed, rec, () -> bus);
    }

    static List<JsonNode> published() throws Exception { return events(bus); }

    // ── Workflow driving (in-process, throw-away SQLite, no kernel) ─────────────

    static final java.time.LocalDateTime NOON = java.time.LocalDateTime.parse("2026-12-03T12:00");

    static ByteArrayOutputStream freshEngine() throws Exception {
        if (WorkflowEngine.store != null) WorkflowEngine.store.close();
        WorkflowEngine.store = WorkflowStore.open(Files.createTempDirectory("mk8fam").resolve("workflows.db"));
        WorkflowEngine.workflows.clear();
        WorkflowEngine.corrToWf.clear();
        WorkflowEngine.isAgent = id -> false;
        WorkflowEngine.authorize = (who, dag, approval) -> null;
        WorkflowEngine.held.clear();
        WorkflowEngine.providers = dag -> null;
        WorkflowEngine.clock = () -> NOON;
        WorkflowEngine.routineManagers = java.util.Set.of("assistant");
        WorkflowEngine.maxFailures = 3;
        return new ByteArrayOutputStream();
    }

    /** A capability call as the assistant makes it in 42's conversation (session tg-42). */
    static void handleWf(String type, String input, String source, String corr, ByteArrayOutputStream out) throws Exception {
        WorkflowEngine.handle(KernelEvent.MAPPER.writeValueAsString(
                KernelEvent.withCorrelation(type, "{\"input\":" + input + "}", source, corr, "tg-42")), out);
    }

    static JsonNode result(ByteArrayOutputStream out, String corr) throws Exception {
        for (JsonNode e : events(out))
            if (corr.equals(e.path("correlationId").asText()) && e.path("type").asText().equals("capability.result"))
                return KernelEvent.MAPPER.readTree(KernelEvent.MAPPER.readTree(e.path("payload").asText()).path("result").asText());
        throw new AssertionError("no result for " + corr + ": " + events(out));
    }

    static List<JsonNode> invokes(ByteArrayOutputStream out) throws Exception {
        List<JsonNode> list = new ArrayList<>();
        for (JsonNode e : events(out)) if (e.path("type").asText().equals("capability.invoke")) list.add(e);
        return list;
    }

    static List<JsonNode> events(ByteArrayOutputStream out) throws Exception {
        List<JsonNode> list = new ArrayList<>();
        var in = new ByteArrayInputStream(out.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) list.add(KernelEvent.MAPPER.readTree(f));
        return list;
    }

    static JsonNode payload(JsonNode ev) throws Exception { return KernelEvent.MAPPER.readTree(ev.path("payload").asText()); }

    // ── Runner ──────────────────────────────────────────────────────────────────

    interface Body  { void run() throws Exception; }
    interface Probe { boolean closed() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS     " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL     " + name + " → " + t); }
    }

    static void leak(String name, Probe probe) {
        try {
            if (probe.closed()) { xpass++; System.out.println("  XPASS    " + name); }
            else                { xfail++; System.out.println("  XFAIL    " + name); }
        } catch (Throwable t) { failed++; System.out.println("  FAIL     " + name + " (the probe broke) → " + t); }
    }

    static void pending(String name, String why) {
        pending++;
        System.out.println("  PENDING  " + name + " — " + why);
    }

    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}
