///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/Kernel.java
//SOURCES ../kernel/interceptors/access/AccessInterceptor.java
//SOURCES ../projects/t-kiwi/system/console/Channel.java
//SOURCES ../projects/t-kiwi/system/workflow/WorkflowEngine.java
//SOURCES ../projects/t-kiwi/system/context/ContextPlugin.java
//SOURCES ../projects/t-kiwi/system/family/FamilyPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * FamilyTests — the multi-person (family/team) mode: docs/kiwi/family-design.md §4 and the F1
 * redesign, docs/kiwi/family-f1-redesenho.md.
 *
 * Run from the repository root:   jbang tests/Setup.java   then   jbang tests/FamilyTests.java
 *
 * Three kinds of test:
 *  - V0 (must pass, in every phase): one person — today's owner — sees exactly what she sees today.
 *    It checks only what the person can observe: the messages shown and where, the session of her
 *    conversation, the name of a captured key. Decision 14: no phase may change it.
 *  - F1 (must pass from F1 on): V1–V10, closed by the family plugin (the registry, and the access
 *    policy it publishes) and the generic parts that apply the policy without knowing the family:
 *    the kernel's AccessInterceptor (built here from the real manifests' "guarded" capabilities),
 *    the channel contract (Channel.java) and the context. The bus is simulated: whatever the family
 *    publishes is handed to them as the kernel would.
 *  - V11–V23 (leaks): written before the code that closes them. Each one either probes today's code
 *    and shows the leak (XFAIL), or is still PENDING because what it needs does not exist yet. An
 *    XFAIL that starts passing is reported as XPASS: the phase that closed it turns it into a plain
 *    test. Neither XFAIL nor PENDING fails the run; V0 and F1 do.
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
        test("V0f with the family plugin she is the admin and sees the same",      FamilyTests::v0WithFamily);

        System.out.println("\nF1 — the family plugin and the access policy (must pass)");
        test("V1  a goal note 📌 reaches only who takes care of the house",       FamilyTests::v1OwnerNoteToAdmin);
        test("V2  a system incident ⚠️ reaches only the admin",                     FamilyTests::v2SystemErrorToAdmin);
        test("V3  a member's \"aprovo\" on a house approval is refused",           FamilyTests::v3MemberCannotApprove);
        test("V4  send to another person's session is refused",                    FamilyTests::v4SendToOther);
        test("V5  space.notify: only between people who share a space",            FamilyTests::v5Recado);
        test("V6  person.list hides a space from a non-member",                    FamilyTests::v6ListHidesSpace);
        test("V7  a removed person is refused at once, without restart",           FamilyTests::v7RemovalAtOnce);
        test("V8  after /reset she is still the same person",                      FamilyTests::v8ResetSamePerson);
        test("V9  a member's preference changes only her profile; the Soul is the house's", FamilyTests::v9OwnProfile);
        test("V10 who is who holds with the family plugin stopped",                FamilyTests::v10WithoutFamily);
        test("F1  person.add: admin only; she talks at once and joins familia",    FamilyTests::f1PersonAdd);
        test("F1  keys, installs and routines are refused to a member",            FamilyTests::f1Guarded);
        test("F1  a captured key goes to the vault with her session",              FamilyTests::f1SecretCarriesSession);
        test("F1  migration: the accounts the channels allow are the owner's",     FamilyTests::f1Migration);
        test("F1  the family plugin is the one policy provider",                   FamilyTests::f1OneProvider);

        System.out.println("\nLeaks — expected to fail until their phase closes them");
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

    // ── F1: the household ───────────────────────────────────────────────────────

    static final Path REPO = Path.of(System.getProperty("user.dir"));
    static final Path KIWI = REPO.resolve("projects/t-kiwi");
    static final Path SYSTEM = KIWI.resolve("system");
    static Path home;

    /** A house: Gazolla (admin, 42), Ana (membro, 77, in familia), Pedro (membro, 88, only in obra). */
    static void house() throws Exception {
        home = Files.createTempDirectory("mk8house");
        Files.createDirectories(home.resolve("data/family"));
        Files.createDirectories(home.resolve("mind"));
        Files.writeString(home.resolve("data/family/users.json"), """
            {"version": 1,
             "people": [
               {"id": "dono",  "name": "Gazolla", "role": "admin",  "primary": true, "accounts": ["telegram:42", "console:local"]},
               {"id": "ana",   "name": "Ana",     "role": "membro", "accounts": ["telegram:77"]},
               {"id": "pedro", "name": "Pedro",   "role": "membro", "accounts": ["telegram:88"]}],
             "spaces": {"familia": ["dono", "ana"], "obra": ["dono", "pedro"]},
             "channels": {"telegram": "tg", "console": "console"}}""");
        plugins(home);
    }

    /** Points the family and the context at {@code root}; the context has heard no policy yet. */
    static void plugins(Path root) throws Exception {
        FamilyPlugin.file = root.resolve("data/family/users.json");
        ContextPlugin.mindDir = root.resolve("mind");
        ContextPlugin.templatesDir = SYSTEM.resolve("context/templates");
        ContextPlugin.configure(KernelEvent.MAPPER.readTree(SYSTEM.resolve("context/plugin.json").toFile()).path("context"));
        ContextPlugin.policy = null;
        ContextPlugin.policyAsked = false;
        ContextPlugin.policySource = () -> null;
        guard = null;
    }

    /** The access.policy event the family publishes now (from its registry). */
    static KernelEvent policyEvent() throws Exception {
        var out = new ByteArrayOutputStream();
        FamilyPlugin.publishPolicy(out);
        return KernelEvent.MAPPER.readValue(KernelEvent.MAPPER.writeValueAsString(published(out, "access.policy")), KernelEvent.class);
    }

    /** What the bus does with a policy: every subscriber hears it (the interceptor, the channel, the context). */
    static void spread(Channel ch) throws Exception {
        KernelEvent ev = policyEvent();
        check(!guard().intercept(ev, null), "the provider's policy goes on");
        if (ch != null) ch.handle(ev);
        ContextPlugin.heard(KernelEvent.MAPPER.readTree(ev.payload()));
    }

    static Channel family(String allowed) throws Exception {
        var ch = channel(allowed);
        spread(ch);
        return ch;
    }

    // The kernel's AccessInterceptor, configured from the real manifests (what is "guarded", who offers a policy).
    static AccessInterceptor guard;
    static final List<String> refusals = new ArrayList<>();

    static AccessInterceptor guard() throws Exception {
        if (guard != null) return guard;
        refusals.clear();
        KernelBus fake = new KernelBus() {
            @Override public void sendTo(String pluginId, String json) { refusals.add(json); }
            @Override public void route(KernelEvent event) {}
            @Override public void addPendingRoute(String corrId, String sourcePluginId) {}
            @Override public String removePendingRoute(String corrId) { return null; }
        };
        guard = new AccessInterceptor(fake, new KernelConfig(KIWI, null, Set.of("workspace", "data", "logs", "mind", ".chat")));
        guard.onStart();
        return guard;
    }

    /** True when the kernel stops capability name, called from session, before any plugin sees it. */
    static boolean refused(String name, String session) throws Exception {
        KernelEvent inv = KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"" + name + "\",\"input\":{}}", "assistant", "c1", session);
        return guard().intercept(inv, null);
    }

    /** A capability event as the kernel delivers it: capability.<name> {input}, from source, in session. */
    static String cap(String name, String input, String source, String session) throws Exception {
        return KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability." + name,
                "{\"name\":\"" + name + "\",\"input\":" + input + "}", source, "c1", session));
    }

    static ByteArrayOutputStream famBus, ctxBus;

    /** The family plugin's reply to name(input) asked by the assistant in session (the kernel let it through). */
    static JsonNode fam(String name, String input, String session) throws Exception {
        famBus = new ByteArrayOutputStream();
        FamilyPlugin.handle(cap(name, input, "assistant", session), famBus);
        return reply(famBus);
    }

    /** context's reply to name(input) asked by the assistant in session. */
    static JsonNode ctx(String name, String input, String session) throws Exception {
        ctxBus = new ByteArrayOutputStream();
        ContextPlugin.handle(cap(name, input, "assistant", session), ctxBus);
        return reply(ctxBus);
    }

    static JsonNode reply(ByteArrayOutputStream out) throws Exception {
        for (JsonNode e : events(out))
            if (e.path("type").asText().equals("capability.result") || e.path("type").asText().equals("capability.error")) return e;
        throw new AssertionError("no reply: " + events(out));
    }

    static boolean ok(JsonNode reply) { return reply.path("type").asText().equals("capability.result"); }

    static String reason(JsonNode reply) throws Exception { return payload(reply).path("reason").asText(""); }

    static JsonNode resultOf(JsonNode reply) throws Exception {
        JsonNode r = payload(reply).path("result");
        return r.isTextual() && r.asText().startsWith("{") ? KernelEvent.MAPPER.readTree(r.asText()) : r;
    }

    static JsonNode published(ByteArrayOutputStream out, String type) throws Exception {
        for (JsonNode e : events(out)) if (e.path("type").asText().equals(type)) return e;
        return null;
    }

    static void v0WithFamily() throws Exception {
        Path root = Files.createTempDirectory("mk8born");
        Files.createDirectories(root.resolve("mind"));
        Files.writeString(root.resolve("mind/User.md"), "# Perfil\n\n- **Nome:** Gazolla\n- Prefere respostas curtas\n");
        plugins(root);
        var ch = channel("42");
        ch.announce();                                                         // the channel introduces itself
        JsonNode accounts = published().get(0);
        check(accounts.path("type").asText().equals("channel.accounts")
                && payload(accounts).path("channel").asText().equals("telegram") && payload(accounts).path("prefix").asText().equals("tg")
                && payload(accounts).path("accounts").toString().equals("[\"42\"]"), "announced: " + accounts);
        famBus = new ByteArrayOutputStream();
        FamilyPlugin.handle(accounts.toString(), famBus);                      // the registry is born: 42 is the owner's
        JsonNode policy = payload(published(famBus, "access.policy"));
        JsonNode owner = policy.path("principals").get(0);
        check(policy.path("principals").size() == 1 && owner.path("guarded").asBoolean() && owner.path("primary").asBoolean()
                && owner.path("sessions").toString().equals("[\"tg-42\"]"), "she is the admin: " + policy);
        spread(ch);
        check(resultOf(ctx("context.status", "{}", "tg-42")).path("userProfile").asText().contains("respostas curtas"), "her profile, where it was");
        check(!refused("budget.approval.decide", "tg-42"), "she approves, as before");
        ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"steward pede aprovação\"}", "budget"));
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"MCP\",\"message\":\"down\"}", "kernel"));
        check(rec.shown.equals(List.of("text:42:🔔 steward pede aprovação", "text:42:⚠️ MCP: down")), "shown: " + rec.shown);
        ch.session("42");
        check(ch.send("todos", null, "tg-42").equals("sent to 1 conversation(s)"), "to her conversations");
    }

    static void v1OwnerNoteToAdmin() throws Exception {
        house();
        var ch = family("42");
        ch.session("77");                                                       // Ana talked today
        ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"📌 #1 nota do objetivo\"}", "context"));
        check(rec.shown.equals(List.of("text:42:🔔 📌 #1 nota do objetivo")), "shown: " + rec.shown);
    }

    static void v2SystemErrorToAdmin() throws Exception {
        house();
        var ch = family("42");
        ch.session("77");
        ch.handle(KernelEvent.of("system.error", "{\"source\":\"MCP\",\"message\":\"down\"}", "kernel"));
        check(rec.shown.equals(List.of("text:42:⚠️ MCP: down")), "shown: " + rec.shown);
    }

    static void v3MemberCannotApprove() throws Exception {
        house();
        spread(null);
        check(refused("budget.approval.decide", "tg-77") && refused("budget.approval.revoke", "tg-77"), "Ana is refused");
        check(payload(KernelEvent.MAPPER.readTree(refusals.get(0))).path("reason").asText().contains("'ana' may not"), "told why: " + refusals);
        check(!refused("budget.approval.decide", "tg-42"), "the admin goes on");
        check(!refused("budget.status", "tg-77"), "what is not guarded goes on");
    }

    static void v4SendToOther() throws Exception {
        house();
        var ch = family("42");
        ch.session("42");
        ch.session("77");
        try { ch.send("mensagem forjada", "tg-77", "tg-88"); throw new AssertionError("Pedro sent to Ana's conversation"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("recado"), e.getMessage()); }
        try { ch.send("mensagem forjada", "42", "tg-77"); throw new AssertionError("Ana sent to the admin's"); }
        catch (IllegalArgumentException expected) {}
        check(!rec.shown.contains("text:77:mensagem forjada") && !rec.shown.contains("text:42:mensagem forjada"), "shown: " + rec.shown);
        check(ch.send("oi", "tg-77", "tg-77").equals("sent") && rec.last().equals("text:77:oi"), "to herself");
        check(ch.send("todas", null, "tg-77").equals("sent to 1 conversation(s)") && rec.last().equals("text:77:todas"), "her conversations only");
    }

    static void v5Recado() throws Exception {
        house();
        JsonNode r = fam("space.notify", "{\"to\":\"Ana\",\"text\":\"traz pão\"}", "tg-88");
        check(!ok(r) && reason(r).contains("share no space"), "Pedro and Ana share no space: " + r);
        r = fam("space.notify", "{\"to\":\"gazolla\",\"text\":\"cheguei\"}", "tg-77");
        check(ok(r), "Ana → Gazolla: " + r);
        JsonNode notice = published(famBus, "owner.notify");
        check(notice != null && payload(notice).path("to").asText().equals("dono"), "a notice to dono: " + events(famBus));
        var ch = family("42");
        ch.session("77");
        ch.session("88");
        ch.handle(KernelEvent.of("owner.notify", notice.path("payload").asText(), "family"));
        check(rec.shown.equals(List.of("text:42:💬 Recado de Ana: cheguei")), "only Gazolla sees it: " + rec.shown);
        check(!ok(fam("space.notify", "{\"to\":\"Ninguém\",\"text\":\"x\"}", "tg-42")), "nobody by that name");
    }

    static void v6ListHidesSpace() throws Exception {
        house();
        JsonNode r = resultOf(fam("person.list", "{}", "tg-77"));
        List<String> spaces = new ArrayList<>();
        r.path("spaces").fieldNames().forEachRemaining(spaces::add);
        List<String> people = new ArrayList<>();
        r.path("people").forEach(p -> people.add(p.path("id").asText()));
        check(spaces.equals(List.of("familia")) && people.equals(List.of("dono", "ana")), "Ana sees: " + r);
        check(r.path("people").get(0).path("accounts").isMissingNode(), "nobody else's accounts: " + r);
        JsonNode admin = resultOf(fam("person.list", "{}", "tg-42"));
        check(admin.path("spaces").has("obra") && admin.path("people").size() == 3, "the admin sees all: " + admin);
    }

    static void v7RemovalAtOnce() throws Exception {
        house();
        var ch = family("42");
        check(ch.allowed("77"), "Ana talks to Kiwi");
        check(refused("person.remove", "tg-77"), "a member removes nobody");
        check(!ok(fam("person.remove", "{\"id\":\"dono\"}", "tg-42")), "the last admin stays");
        check(ok(fam("person.remove", "{\"id\":\"ana\"}", "tg-42")), "the admin removes Ana");
        JsonNode policy = published(famBus, "access.policy");
        check(policy != null, "the new policy is published: " + events(famBus));
        ch.handle(KernelEvent.MAPPER.readValue(policy.toString(), KernelEvent.class));
        check(!ch.allowed("77") && ch.allowed("42"), "refused at once, no restart");
        ch.inbound("77", "77", "oi", null);
        check(rec.last().startsWith("text:77:Access denied"), "shown: " + rec.shown);
    }

    static void v8ResetSamePerson() throws Exception {
        house();
        var ch = family("42");
        ch.inbound("77", "77", "/reset", null);
        String s = ch.session("77");
        check(s.startsWith("tg-77-") && ch.principalOfSession(s).id().equals("ana"), "still Ana for the channel: " + s);
        check(refused("secret.set", s) && !refused("secret.set", "tg-42-1a2b3c4d"), "and for the kernel");
        check(resultOf(fam("person.list", "{}", s)).path("you").path("id").asText().equals("ana"), "and for the family");
    }

    static void v9OwnProfile() throws Exception {
        house();
        spread(null);
        Path mind = home.resolve("mind");
        check(ok(ctx("context.save", "{\"scope\":\"user\",\"content\":\"Nome: Ana\\nPrefere áudio\",\"version\":\"new\"}", "tg-77")), "Ana saves hers");
        check(Files.readString(mind.resolve("users/ana/User.md")).contains("Prefere áudio") && !Files.exists(mind.resolve("User.md")),
                "only her profile");
        JsonNode st = resultOf(ctx("context.status", "{}", "tg-77"));
        check(st.path("userProfile").asText().contains("Prefere áudio") && st.path("you").path("id").asText().equals("ana"), "status: " + st);
        check(resultOf(ctx("context.status", "{}", "tg-42")).path("userProfile").isMissingNode(), "not in Gazolla's");
        JsonNode soul = ctx("context.save", "{\"scope\":\"soul\",\"content\":\"x\",\"ratified\":true}", "tg-77");
        check(!ok(soul) && reason(soul).contains("the house's"), "the Soul is the house's: " + soul);
        check(ok(ctx("context.save", "{\"scope\":\"soul\",\"content\":\"x\",\"ratified\":true,\"version\":\"new\"}", "tg-42")), "the admin ratifies it");
    }

    static void v10WithoutFamily() throws Exception {
        house();
        var ch = family("42");                                                  // heard once; the family is not asked again
        FamilyPlugin.file = home.resolve("data/family/gone.json");
        check(ch.principalOfSession("tg-88-1a2b3c4d").id().equals("pedro") && ch.allowed("88"), "the channel knows Pedro");
        check(ch.principalOfSession("tg--100123") == null && ch.principalOfSession(null) == null, "groups and strangers: nobody");
        check(refused("secret.set", "tg--100123") && refused("secret.set", "tg-999") && !refused("secret.set", null),
                "the kernel: a group or a stranger is refused, a plugin is not");
        check(resultOf(ctx("context.status", "{}", "console-local")).path("you").path("id").asText().equals("dono"), "the context knows the owner");
    }

    static void f1PersonAdd() throws Exception {
        house();
        var ch = family("42");
        check(refused("person.add", "tg-77"), "a member adds nobody");
        check(!ch.allowed("99"), "not yet");
        JsonNode r = fam("person.add", "{\"name\":\"Bia\",\"channel\":\"telegram:99\"}", "tg-42");
        check(ok(r) && resultOf(r).path("added").asText().equals("bia"), "added: " + r);
        spread(ch);
        check(ch.allowed("99") && ch.principalOfSession("tg-99").name().equals("Bia"), "she talks at once");
        check(ok(fam("space.notify", "{\"to\":\"ana\",\"text\":\"oi\"}", "tg-99")), "in familia with Ana");
        check(!ok(fam("person.add", "{\"name\":\"Outra\",\"channel\":\"telegram:99\"}", "tg-42")), "an account is one person's");
        check(!ok(fam("person.add", "{\"name\":\"Sem\",\"channel\":\"99\"}", "tg-42")), "channel is <channel>:<id>");
    }

    static void f1Guarded() throws Exception {
        house();
        spread(null);
        for (String c : List.of("secret.set", "secret.request", "tool.plugin.install", "tool.plugin.apply", "tool.plugin.remove",
                "system.workflow.routine.save", "system.workflow.routine.run", "system.workflow.routine.delete",
                "person.add", "person.update", "person.remove", "space.set")) {
            check(refused(c, "tg-77"), c + ": Ana is refused");
            check(!refused(c, "tg-42"), c + ": the admin goes on");
            check(!refused(c, null), c + ": a plugin or a routine (no session) goes on");
        }
        for (String c : List.of("secret.get", "secret.has", "system.workflow.routine.list", "person.list", "space.notify", "context.save"))
            check(!refused(c, "tg-77"), c + " is not guarded");
    }

    static void f1SecretCarriesSession() throws Exception {
        house();
        var ch = family("42");
        ch.session("42");
        ch.handle(KernelEvent.of("secret.elicit", "{\"sessionId\":\"tg-42\",\"key\":\"X_KEY\",\"prompt\":\"?\"}", "vault"));
        ch.inbound("42", "42", "valor", 3);
        JsonNode set = published().get(0);
        check(set.path("sessionId").asText().equals("tg-42") && payload(set).path("name").asText().equals("secret.set"), "with her session: " + set);
    }

    static void f1Migration() throws Exception {
        house();
        famBus = new ByteArrayOutputStream();
        FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.of("channel.accounts",
                "{\"channel\":\"discord\",\"prefix\":\"dc\",\"accounts\":[\"555\"]}", "discord")), famBus);
        FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.of("channel.accounts",
                "{\"channel\":\"telegram\",\"prefix\":\"tg\",\"accounts\":[\"42\",\"77\",\"66\"]}", "telegram")), famBus);
        JsonNode list = resultOf(fam("person.list", "{}", "tg-42"));
        check(list.path("people").get(0).path("accounts").toString().equals("[\"telegram:42\",\"console:local\",\"discord:555\",\"telegram:66\"]"),
                "new accounts are the owner's: " + list);
        check(list.path("people").get(1).path("accounts").toString().equals("[\"telegram:77\"]"), "Ana's stays Ana's: " + list);
        spread(null);
        check(!refused("secret.set", "dc-555"), "the owner on Discord, by its own prefix");
    }

    static void f1OneProvider() throws Exception {
        house();
        guard();
        check(!guard.intercept(policyEvent(), null), "the family's policy is believed");
        KernelEvent forged = KernelEvent.of("access.policy",
                "{\"principals\":[{\"id\":\"x\",\"guarded\":true,\"sessions\":[\"tg-77\"]}]}", "tool-weather");
        check(guard.intercept(forged, null), "another plugin's is dropped");
        check(refused("secret.set", "tg-77"), "and changes nothing");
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
        handleWf(type, input, source, corr, "tg-42", out);
    }

    static void handleWf(String type, String input, String source, String corr, String session, ByteArrayOutputStream out) throws Exception {
        WorkflowEngine.handle(KernelEvent.MAPPER.writeValueAsString(
                KernelEvent.withCorrelation(type, "{\"input\":" + input + "}", source, corr, session)), out);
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
