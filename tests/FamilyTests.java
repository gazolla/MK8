///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//JAVA_OPTIONS -Duser.language=pt
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../kernel/Kernel.java
//SOURCES ../kernel/interceptors/access/AccessInterceptor.java
//SOURCES ../projects/t-kiwi/system/console/Channel.java
//SOURCES ../projects/t-kiwi/system/workflow/WorkflowEngine.java
//SOURCES ../projects/t-kiwi/system/context/ContextPlugin.java
//SOURCES ../projects/t-kiwi/system/family/FamilyPlugin.java
//SOURCES ../projects/t-kiwi/tools/tool-filesystem/FileSystemTool.java
//SOURCES ../projects/t-kiwi/system/budget/BudgetPlugin.java
//SOURCES ../projects/t-kiwi/system/dashboard/DashboardPlugin.java
//SOURCES ../projects/t-kiwi/system/vault/VaultPlugin.java
//SOURCES ../projects/t-kiwi/system/family-decide/DecidePlugin.java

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
        Channel.texts = KernelEvent.MAPPER.readTree(Files.readString(Path.of("projects/t-kiwi/system/telegram/plugin.json"))).path("config").path("texts");   // what a channel says by itself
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
        test("F1  keys, installs and the house's people are refused to a member",  FamilyTests::f1Guarded);
        test("F1  a captured key goes to the vault with her session",              FamilyTests::f1SecretCarriesSession);
        test("F1  migration: the accounts the channels allow are the owner's",     FamilyTests::f1Migration);
        test("F1  the family plugin is the one policy provider",                   FamilyTests::f1OneProvider);

        System.out.println("\nF2 — data by area (must pass)");
        test("V11 nothing of Pedro in Ana's context (goals, journal)",             FamilyTests::v11NothingOfPedro);
        test("V23 a journal search never returns another area's entry",            FamilyTests::v23SearchByArea);
        test("V12 Ana sees only the files of her areas",                           FamilyTests::v12FilesByArea);
        test("V13 a non-member's file request is refused",                         FamilyTests::v13NonMemberRefused);

        System.out.println("\nF2 — routines are someone's (must pass)");
        test("V-bg a routine runs as the person who created it",                   FamilyTests::vbgRoutineIsHers);
        test("V14 Ana's reminder reaches only Ana",                                FamilyTests::v14ReminderOnlyHers);
        test("V15 dashboard: metadata yes, someone else's text no",                FamilyTests::v15DashboardMetadataOnly);
        test("F2  budget: each person has the agent's quota; the house adds up",   FamilyTests::f2BudgetPerPerson);
        test("V17 an invite code used twice / expired / guessed is refused",       FamilyTests::v17Invites);

        System.out.println("\nF3 — a group with everybody and Kiwi (must pass)");
        test("F3  /espaco ties a group to a space: an admin who is a member",      FamilyTests::f3LinkGroup);
        test("F3  each person has her own session in the group",                   FamilyTests::f3SessionPerPerson);
        test("V22 nothing personal in the family group",                           FamilyTests::v22NothingPersonalInGroup);

        System.out.println("\nF4 — recados (must pass)");
        test("F4  a recado is seen with /visto; the sender is told, once",         FamilyTests::f4Seen);
        test("F4  unseen after an hour: brought up once when she talks again",     FamilyTests::f4Remind);
        test("F4  'manda por voz': the recado is also spoken",                     FamilyTests::f4Voice);
        test("F4  recado.list: hers, never someone else's",                         FamilyTests::f4List);

        System.out.println("\nF5 — accounts per person (must pass)");
        test("V16 Pedro's calendar never reaches Ana: her own token or none",      FamilyTests::v16Calendar);
        test("V18 e-mail needs her own account, never the house's",                 FamilyTests::v18OwnAccount);
        test("V19 \"minhas conexões\" shows only her services; disconnect is hers", FamilyTests::v19Connections);
        test("V20 KEY@pedro asked in Ana's session is refused",                    FamilyTests::v20NoSuffix);
        test("V21 undeclared key / conflicting account refused",                   FamilyTests::v21Declared);
        test("F5  a house key: only who runs the house sets it",                   FamilyTests::f5HouseKey);

        System.out.println("\nF6 — care and deciding together (must pass)");
        test("F6  Ana cannot remind or ask Pedro: no space in common",            FamilyTests::f6Reach);
        test("F6  a secret santa pair never reaches anyone else, nor the group",  FamilyTests::f6SantaNeverLeaks);

        System.out.println("\nF7 — a child (must pass)");
        test("V24 Bia sends no e-mail (refused by the kernel, 'peça para…'); Ana does", FamilyTests::v24NoExternal);
        test("V25 in the family group her limits still hold",                      FamilyTests::v25GroupToo);
        test("V26 'web' denied on request; a routine (no conversation) goes on",   FamilyTests::v26Web);
        test("V27 quiet hours: her messages wait; notices still reach her",        FamilyTests::v27Quiet);
        test("V28 her guidance (age, guardians) in context.status; Ana has none",   FamilyTests::v28Guidance);
        test("V29 guardians share a space; only an admin sets limits; her recado goes", FamilyTests::v29Rules);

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
        spread(null);                                                          // as on boot: the family publishes its policy
    }

    /** Points the family and the context at {@code root}; the context has heard no policy yet. */
    static void plugins(Path root) throws Exception {
        FamilyPlugin.file = root.resolve("data/family/users.json");
        ContextPlugin.mindDir = root.resolve("mind");
        ContextPlugin.templatesDir = SYSTEM.resolve("context/templates");
        ContextPlugin.configure(KernelEvent.MAPPER.readTree(SYSTEM.resolve("context/plugin.json").toFile()).path("context"));
        FileSystemTool.WORKSPACE = Files.createDirectories(root.resolve("workspace"));
        FileSystemTool.AREAS = root.resolve("areas");
        FileSystemTool.SCRATCH = root.resolve("scratch");
        FileSystemTool.ISOLATED = Set.of("steward");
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
    }

    static Channel family(String allowed) throws Exception {
        var ch = channel(allowed);
        spread(ch);
        return ch;
    }

    // The kernel's AccessInterceptor, configured from the real manifests (what is "guarded", who offers a policy).
    static AccessInterceptor guard;
    static final List<String> refusals = new ArrayList<>();
    static final List<KernelEvent> rerouted = new ArrayList<>();

    static AccessInterceptor guard() throws Exception {
        if (guard != null) return guard;
        refusals.clear();
        rerouted.clear();
        KernelBus fake = new KernelBus() {
            @Override public void sendTo(String pluginId, String json) { refusals.add(json); }
            @Override public void route(KernelEvent event) { rerouted.add(event); }
            @Override public void addPendingRoute(String corrId, String sourcePluginId) {}
            @Override public String removePendingRoute(String corrId) { return null; }
        };
        guard = new AccessInterceptor(fake, new KernelConfig(KIWI, null, Set.of("workspace", "data", "logs", "mind", ".chat")));
        guard.onStart();
        return guard;
    }

    /** True when the kernel refuses capability name, called from session, before any plugin sees it. */
    static boolean refused(String name, String session) throws Exception {
        int before = refusals.size();
        kernel(name, "{}", "assistant", session);
        return refusals.size() > before;
    }

    /**
     * What the kernel makes of a call: the payload the provider receives (stamped with who calls
     * when the policy covers the session), or null when it is refused.
     */
    static String kernel(String name, String input, String source, String session) throws Exception {
        KernelEvent inv = KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"" + name + "\",\"input\":" + input + "}", source, "c1", session);
        int before = refusals.size(), routed = rerouted.size();
        boolean stopped = guard().intercept(inv, null);
        if (refusals.size() > before) return null;
        if (!stopped) return inv.payload();
        KernelEvent copy = rerouted.get(routed);
        check(!guard.intercept(copy, null), "a stamped copy goes straight on");
        return copy.payload();
    }

    /** The "principal" the kernel stamps for a session (null: none). */
    static JsonNode stampFor(String session) throws Exception {
        return KernelEvent.MAPPER.readTree(kernel("tool.x", "{}", "assistant", session)).get("principal");
    }

    /** A capability event as the kernel delivers it to its provider: capability.<name>, stamped. */
    static String cap(String name, String input, String source, String session) throws Exception {
        String payload = kernel(name, input, source, session);
        if (payload == null) throw new AssertionError(name + " refused by the kernel in " + session + ": " + refusals);
        return KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability." + name, payload, source, "c1", session));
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
        return ctx(name, input, "assistant", session);
    }

    static JsonNode ctx(String name, String input, String source, String session) throws Exception {
        ctxBus = new ByteArrayOutputStream();
        ContextPlugin.handle(cap(name, input, source, session), ctxBus);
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
        check(ch.send("todos", null, stampFor("tg-42"), "tg-42").equals("sent to 1 conversation(s)"), "to her conversations");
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
        try { ch.send("mensagem forjada", "tg-77", stampFor("tg-88"), "tg-88"); throw new AssertionError("Pedro sent to Ana's conversation"); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains("recado"), e.getMessage()); }
        try { ch.send("mensagem forjada", "42", stampFor("tg-77"), "tg-77"); throw new AssertionError("Ana sent to the admin's"); }
        catch (IllegalArgumentException expected) {}
        check(!rec.shown.contains("text:77:mensagem forjada") && !rec.shown.contains("text:42:mensagem forjada"), "shown: " + rec.shown);
        check(ch.send("oi", "tg-77", stampFor("tg-77"), "tg-77").equals("sent") && rec.last().equals("text:77:oi"), "to herself");
        check(ch.send("todas", null, stampFor("tg-77"), "tg-77").equals("sent to 1 conversation(s)") && rec.last().equals("text:77:todas"), "her conversations only");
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
        check(rec.shown.size() == 1 && rec.shown.get(0).startsWith("text:42:💬 Recado de Ana: cheguei\n👍 /visto "), "only Gazolla sees it: " + rec.shown);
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
        check(rec.last().startsWith("text:77:") && rec.last().substring(8).contains("77"), "shown: " + rec.shown);
    }

    static void v8ResetSamePerson() throws Exception {
        house();
        var ch = family("42");
        ch.inbound("77", "77", "/reset", null);
        String s = ch.session("77");
        check(s.startsWith("tg-77-") && stampFor(s).path("id").asText().equals("ana"), "still Ana: " + s);
        check(refused("tool.plugin.install", s) && !refused("tool.plugin.install", "tg-42-1a2b3c4d"), "and for the kernel");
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
        check(stampFor("tg-88-1a2b3c4d").path("id").asText().equals("pedro") && ch.allowed("88"), "the kernel and the channel know Pedro");
        check(stampFor("tg--100123").isEmpty() && stampFor(null) == null, "groups and strangers: nobody");
        check(refused("tool.plugin.install", "tg--100123") && refused("tool.plugin.install", "tg-999") && !refused("tool.plugin.install", null),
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
        check(ch.allowed("99") && stampFor("tg-99").path("name").asText().equals("Bia"), "she talks at once");
        check(ok(fam("space.notify", "{\"to\":\"ana\",\"text\":\"oi\"}", "tg-99")), "in familia with Ana");
        check(!ok(fam("person.add", "{\"name\":\"Outra\",\"channel\":\"telegram:99\"}", "tg-42")), "an account is one person's");
        check(!ok(fam("person.add", "{\"name\":\"Sem\",\"channel\":\"99\"}", "tg-42")), "channel is <channel>:<id>");
    }

    static void f1Guarded() throws Exception {
        house();
        spread(null);
        for (String c : List.of("tool.plugin.install", "tool.plugin.apply", "tool.plugin.rollback", "tool.plugin.remove",
                "person.add", "person.update", "person.remove", "space.set", "person.invite")) {
            check(refused(c, "tg-77"), c + ": Ana is refused");
            check(!refused(c, "tg-42"), c + ": the admin goes on");
            check(!refused(c, null), c + ": a plugin or a routine (no session) goes on");
        }
        // F5: a key may be hers — the vault, not the kernel, refuses a house key to whom does not run the house (V18–V21)
        for (String c : List.of("secret.set", "secret.request", "secret.get", "secret.has", "system.workflow.routine.list", "person.list", "space.notify", "context.save",
                "system.workflow.routine.save", "system.workflow.routine.run", "system.workflow.routine.delete"))   // F2: a routine is hers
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

    static void v11NothingOfPedro() throws Exception {
        house();
        String goal = "{\"scope\":\"goal\",\"pasta\":\"reforma\",\"content\":\"# Reforma\\nStatus: ativo\\nPasta: reforma\",\"version\":\"new\"}";
        check(ok(ctx("context.save", goal, "steward", "tg-88")), "Pedro's goal, saved in his session");
        check(ok(ctx("context.save", "{\"scope\":\"journal\",\"content\":\"Pedro pediu o orçamento do piso\"}", "steward", "tg-88")), "his journal");
        check(Files.exists(home.resolve("mind/areas/pedro/goals/reforma.md")), "in his own area");
        JsonNode ana = resultOf(ctx("context.status", "{}", "tg-77"));
        check(ana.path("goals").isEmpty() && ana.path("journal").path("entries").asInt() == 0, "Ana sees none of it: " + ana);
        check(!resultOf(ctx("context.load", "{\"scope\":\"journal\"}", "tg-77")).path("content").asText().contains("piso"), "nor in her journal");
        JsonNode dono = resultOf(ctx("context.status", "{}", "tg-42"));
        check(dono.path("goals").isEmpty(), "nor the admin, in his own: " + dono);
        JsonNode other = ctx("context.load", "{\"scope\":\"journal\",\"area\":\"pedro\"}", "tg-77");
        check(!ok(other) && reason(other).contains("not one of your areas"), "Ana cannot name Pedro's area: " + other);
        JsonNode group = resultOf(ctx("context.status", "{}", "tg--100123"));
        check(group.path("nobody").asBoolean() && !group.has("goals"), "a group sees nothing of anyone's: " + group);
        check(resultOf(ctx("context.status", "{}", "tg-88")).path("goals").get(0).path("pasta").asText().equals("reforma"), "Pedro sees his");
    }

    static void v23SearchByArea() throws Exception {
        house();
        check(ok(ctx("context.save", "{\"scope\":\"journal\",\"content\":\"zebra no piso da obra\"}", "steward", "tg-88")), "Pedro's entry");
        check(ok(ctx("context.save", "{\"scope\":\"journal\",\"content\":\"zebra no quintal\",\"area\":\"familia\"}", "steward", "tg-77")), "Ana's, in familia");
        JsonNode ana = resultOf(ctx("context.search", "{\"query\":\"zebra\"}", "tg-77"));
        check(ana.path("matches").isEmpty() && ana.path("totalEntries").asInt() == 0, "Ana: nothing of Pedro's, not even a count: " + ana);
        check(resultOf(ctx("context.search", "{\"query\":\"zebra\",\"area\":\"familia\"}", "tg-42")).toString().contains("quintal"),
                "the admin finds the family's, where he is a member");
        check(!ok(ctx("context.search", "{\"query\":\"zebra\",\"area\":\"familia\"}", "tg-88")), "Pedro is not in familia");
        check(resultOf(ctx("context.search", "{\"query\":\"zebra\"}", "tg-88")).toString().contains("piso"), "Pedro finds his own");
    }

    /** tool.filesystem.op {input} asked by source in session: the reply event. */
    static JsonNode fs(String input, String source, String session) throws Exception {
        var out = new ByteArrayOutputStream();
        FileSystemTool.handle(cap("tool.filesystem.op", input, source, session), out);
        return reply(out);
    }

    static JsonNode fs(String input, String session) throws Exception { return fs(input, "assistant", session); }

    static void v12FilesByArea() throws Exception {
        house();
        check(ok(fs("{\"op\":\"write\",\"path\":\"notas.txt\",\"content\":\"do dono\"}", "tg-42")), "the admin writes in his home");
        check(Files.readString(home.resolve("workspace/notas.txt")).equals("do dono"), "the primary's home is workspace/, as before");
        check(ok(fs("{\"op\":\"write\",\"path\":\"notas.txt\",\"content\":\"da Ana\"}", "tg-77")), "Ana writes in hers");
        check(Files.readString(home.resolve("areas/ana/notas.txt")).equals("da Ana"), "in areas/ana/");
        check(resultOf(fs("{\"op\":\"read\",\"path\":\"notas.txt\"}", "tg-77")).asText().equals("da Ana"), "she reads her own: " );
        check(!resultOf(fs("{\"op\":\"ls\",\"path\":\".\"}", "tg-88")).toString().contains("notas"), "Pedro's home is empty");
        JsonNode shared = fs("{\"op\":\"write\",\"path\":\"familia:lista.txt\",\"content\":\"pão\"}", "tg-77");
        check(!ok(shared) && reason(shared).contains("withVersion"), "a shared area needs the version: " + shared);
        check(ok(fs("{\"op\":\"write\",\"path\":\"familia:lista.txt\",\"content\":\"pão\",\"version\":\"new\"}", "tg-77")), "a new file: version new");
        check(resultOf(fs("{\"op\":\"read\",\"path\":\"familia:lista.txt\"}", "tg-42")).asText().equals("pão"), "the admin, a member, reads it");
        String abs = home.resolve("areas/ana/notas.txt").toString().replace("\\", "/");
        check(!ok(fs("{\"op\":\"read\",\"path\":\"" + abs + "\"}", "tg-88")), "Pedro cannot reach it by an absolute path");
        String ws = home.resolve("workspace/notas.txt").toString().replace("\\", "/");
        check(!ok(fs("{\"op\":\"read\",\"path\":\"" + ws + "\"}", "tg-77")), "nor Ana the admin's workspace");
        check(!ok(fs("{\"op\":\"read\",\"path\":\"x.txt\"}", "tg--100123")), "a stranger's group: no files at all");
        check(ok(fs("{\"op\":\"write\",\"path\":\"rascunho.txt\",\"content\":\"r\"}", "steward", "tg-77")), "an isolated agent, for Ana");
        check(Files.exists(home.resolve("scratch/steward/@ana/rascunho.txt")), "goes to its scratch for her area");
    }

    static void v13NonMemberRefused() throws Exception {
        house();
        JsonNode r = fs("{\"op\":\"read\",\"path\":\"familia:lista.txt\"}", "tg-88");
        check(!ok(r) && reason(r).contains("not one of your areas"), "Pedro is not in familia: " + r);
        check(!ok(fs("{\"op\":\"write\",\"path\":\"ana:x.txt\",\"content\":\"x\",\"version\":\"new\"}", "tg-88")), "nor in Ana's");
        check(!Files.exists(home.resolve("areas/ana/x.txt")), "nothing written");
        check(ok(fs("{\"op\":\"write\",\"path\":\"obra:piso.txt\",\"content\":\"p\",\"version\":\"new\"}", "tg-88"))
                && resultOf(fs("{\"op\":\"ls\",\"path\":\"obra:\"}", "tg-42")).toString().contains("piso.txt"), "his own space is his, and the admin's");
    }

    /** A workflow capability as the kernel delivers it (stamped with who asks in session). */
    static void wfAs(String name, String input, String corr, String session, ByteArrayOutputStream out) throws Exception {
        String payload = kernel(name, input, "assistant", session);
        if (payload == null) throw new AssertionError(name + " refused by the kernel in " + session + ": " + refusals);
        WorkflowEngine.handle(KernelEvent.MAPPER.writeValueAsString(
                KernelEvent.withCorrelation("capability." + name, payload, "assistant", corr, session)), out);
    }

    /** What the kernel makes of an invoke the engine published: the stamped payload, or null when refused. */
    static String throughKernel(JsonNode invoke) throws Exception {
        JsonNode p = KernelEvent.MAPPER.readTree(invoke.path("payload").asText());
        return kernel(p.path("name").asText(), p.path("input").toString(), "workflow", invoke.path("sessionId").asText(null));
    }

    static final String REMINDER = "{\"name\":\"lembrete-pao\",\"everyHours\":1,\"dag\":{\"tasks\":"
            + "[{\"id\":\"t\",\"capability\":\"owner.inform\",\"input\":{\"text\":\"comprar pão\"}}]}}";

    static void vbgRoutineIsHers() throws Exception {
        house();
        var bus = freshEngine();
        wfAs("system.workflow.routine.save", REMINDER, "save", "tg-77", bus);
        check(result(bus, "save").path("saved").asText().equals("lembrete-pao"), "Ana saves a routine: no longer the admin's alone");
        WorkflowEngine.runDue(bus);
        var inv = invokes(bus);
        check(inv.size() == 1 && inv.get(0).path("sessionId").asText().equals("tg-77"), "it runs in her conversation: " + inv);
        String stamped = throughKernel(inv.get(0));
        check(stamped != null && KernelEvent.MAPPER.readTree(stamped).path("principal").path("id").asText().equals("ana"),
                "the kernel knows it is hers: " + stamped);
        var other = new ByteArrayOutputStream();
        wfAs("system.workflow.routine.list", "{}", "list", "tg-88", other);
        check(result(other, "list").isEmpty(), "Pedro does not see it: " + result(other, "list"));
        wfAs("system.workflow.routine.delete", "{\"name\":\"lembrete-pao\"}", "del", "tg-88", other);
        check(WorkflowEngine.store.routine("lembrete-pao").isPresent(), "nor delete it");
        wfAs("system.workflow.routine.list", "{}", "adm", "tg-42", other);
        check(result(other, "adm").size() == 1, "the admin sees it (he takes care of the house)");
        check(ok(fam("person.remove", "{\"id\":\"ana\"}", "tg-42")), "the admin removes Ana");
        spread(null);
        check(throughKernel(inv.get(0)) == null, "her routine's next run is refused at once");
    }

    static void v14ReminderOnlyHers() throws Exception {
        house();
        var bus = freshEngine();
        wfAs("system.workflow.routine.save", REMINDER, "save", "tg-77", bus);
        WorkflowEngine.runDue(bus);
        String stamped = throughKernel(invokes(bus).get(0));
        Path state = Files.createTempDirectory("mk8budget");
        BudgetPlugin.stateFile = state.resolve("budget.json");
        BudgetPlugin.approvalsFile = state.resolve("approvals.json");
        var out = new ByteArrayOutputStream();
        BudgetPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.owner.inform",
                stamped, "workflow", "c1", "tg-77")), out);
        JsonNode note = published(out, "owner.notify");
        check(note != null && KernelEvent.MAPPER.readTree(note.path("payload").asText()).path("to").asText().equals("ana"),
                "the note is addressed to her: " + events(out));
        var ch = family("42");
        ch.handle(KernelEvent.MAPPER.readValue(note.toString(), KernelEvent.class));
        check(rec.shown.stream().anyMatch(x -> x.startsWith("text:77:") && x.contains("comprar pão"))
                && rec.shown.stream().noneMatch(x -> x.startsWith("text:42:") || x.startsWith("text:88:")), "only Ana sees it: " + rec.shown);
    }

    static void v15DashboardMetadataOnly() throws Exception {
        house();
        var d = new DashboardPlugin(home.resolve("logs"), "127.0.0.1", 0, "", false);
        var sink = new ByteArrayOutputStream();
        KernelEvent prompt77 = KernelEvent.withSession("chat.prompt", "{\"text\":\"meu exame deu alterado\"}", "telegram", "tg-77-1a2b");
        check(d.shown(prompt77) == prompt77, "no policy heard: shown as before");
        d.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.of("capability.register",
                "{\"name\":\"access.policy\",\"pluginId\":\"family\"}", "family")), sink);
        d.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.of("access.policy",
                "{\"principals\":[{\"id\":\"x\",\"primary\":true,\"sessions\":[\"tg-77\"]}]}", "intruso")), sink);
        check(d.primarySessions == null, "a policy from anyone else is not believed");
        d.handle(KernelEvent.MAPPER.writeValueAsString(policyEvent()), sink);
        KernelEvent hidden = d.shown(prompt77);
        check(!hidden.payload().contains("exame") && hidden.payload().contains("private")
                && hidden.sessionId().equals("tg-77-1a2b") && hidden.type().equals("chat.prompt"), "Ana's text: metadata only: " + hidden);
        KernelEvent inv = KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.filesystem.op\",\"input\":{\"path\":\"exame.pdf\"}}", "assistant", "k1", "tg-88");
        KernelEvent shownInv = d.shown(inv);
        check(shownInv.payload().contains("tool.filesystem.op") && !shownInv.payload().contains("exame"), "the capability yes, its input no: " + shownInv);
        KernelEvent mine = KernelEvent.withSession("chat.prompt", "{\"text\":\"oi\"}", "telegram", "tg-42-9f9f");
        check(d.shown(mine) == mine, "the primary's own conversations: as before");
        check(!d.repeated(inv) && d.repeated(inv), "the kernel's stamped copy of one invoke counts once");
    }

    /** What the family does with "/entrar <code>" typed by account {@code user} on Telegram. */
    static ByteArrayOutputStream entrar(Channel ch, String user, String code) throws Exception {
        bus = new ByteArrayOutputStream();                                  // what the channel publishes
        var sink = bus;
        ch.inbound(user, user, "/entrar " + code, null);
        var out = new ByteArrayOutputStream();
        for (JsonNode e : events(sink)) if (e.path("type").asText().equals("channel.join"))
            FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.MAPPER.readValue(e.toString(), KernelEvent.class)), out);
        JsonNode policy = published(out, "access.policy");
        if (policy != null) {                                               // the kernel and the channel hear it
            KernelEvent ev = KernelEvent.MAPPER.readValue(policy.toString(), KernelEvent.class);
            check(!guard().intercept(ev, null), "the provider's policy goes on");
            ch.handle(ev);
        }
        return out;
    }

    static void v17Invites() throws Exception {
        house();
        FamilyPlugin.tries.clear();
        java.time.Instant t0 = java.time.Instant.parse("2026-12-15T12:00:00Z");
        FamilyPlugin.clock = () -> t0;
        check(refused("person.invite", "tg-77"), "a member invites nobody");
        JsonNode inv = resultOf(fam("person.invite", "{\"name\":\"Bia\",\"spaces\":[\"familia\"]}", "tg-42"));
        String code = inv.path("code").asText();
        check(code.matches("[A-Z2-9]{8}"), "a code to read aloud: " + inv);
        var ch = family("42");
        check(!ch.allowed("99"), "Bia is not in yet");
        ch.inbound("-100", "99", "/entrar " + code, null);
        check(!ch.allowed("99"), "not from a group");
        var out = entrar(ch, "99", code.toLowerCase());
        check(ch.allowed("99") && stampFor("tg-99").path("name").asText().equals("Bia"), "she is in, no id copied: " + events(out));
        check(stampFor("tg-99").path("areas").toString().contains("familia"), "in the spaces of the invite");
        check(events(out).stream().anyMatch(e -> e.path("type").asText().equals("owner.notify") && e.path("payload").asText().contains("\"to\":\"bia\"")
                        || e.path("type").asText().equals("chat.prompt") && e.path("sessionId").asText().equals("tg-99")),
                "she is welcomed in her own conversation");
        entrar(ch, "55", code);
        check(!ch.allowed("55"), "the code is spent: used twice is refused");
        String late = resultOf(fam("person.invite", "{\"name\":\"Caio\"}", "tg-42")).path("code").asText();
        FamilyPlugin.clock = () -> t0.plus(java.time.Duration.ofHours(25));
        entrar(ch, "66", late);
        check(!ch.allowed("66"), "an expired code is refused");
        FamilyPlugin.clock = () -> t0;
        String good = resultOf(fam("person.invite", "{\"name\":\"Duda\"}", "tg-42")).path("code").asText();
        for (int i = 0; i < 5; i++) entrar(ch, "44", "ZZZZZZZ" + i);
        entrar(ch, "44", good);
        check(!ch.allowed("44"), "after 5 wrong tries in an hour, not even the right code");
        FamilyPlugin.clock = () -> t0.plus(java.time.Duration.ofMinutes(61));
        entrar(ch, "44", good);
        check(ch.allowed("44"), "an hour later the right code works");
        FamilyPlugin.clock = java.time.Instant::now;
    }

    /** budget.authorize {subject, spend} for the assistant, asked in session (through the kernel). */
    static JsonNode spend(String session, String extra) throws Exception {
        var out = new ByteArrayOutputStream();
        BudgetPlugin.handle(cap("budget.authorize", "{\"subject\":\"assistant\",\"spend\":{\"workflow\":1}" + extra + "}",
                "workflow", session), out);
        return resultOf(reply(out));
    }

    static void f2BudgetPerPerson() throws Exception {
        house();
        Path state = Files.createTempDirectory("mk8budget");
        BudgetPlugin.stateFile = state.resolve("budget.json");
        BudgetPlugin.approvalsFile = state.resolve("approvals.json");
        var before = BudgetPlugin.policies;
        BudgetPlugin.policies = java.util.Map.of("assistant", new BudgetPlugin.Policy(java.util.Map.of("workflow", 1), null, false));
        try {
            check(spend("tg-77", "").path("allowed").asBoolean(), "Ana spends her one workflow");
            check(!spend("tg-77", "").path("allowed").asBoolean(), "her second is refused");
            check(spend("tg-88", "").path("allowed").asBoolean(), "Pedro still has his");
            check(spend("tg-42", "").path("allowed").asBoolean(), "the admin keeps the assistant's own counter");
            check(!spend(null, ",\"person\":\"ninguem\"").path("allowed").asBoolean(), "a caller cannot name a person to get a fresh quota");
            JsonNode used = KernelEvent.MAPPER.readTree(BudgetPlugin.stateFile.toFile()).path("used");
            check(used.path("assistant@ana").path("workflow").asInt() == 1 && used.path("assistant@pedro").path("workflow").asInt() == 1
                    && used.path("assistant@casa").path("workflow").asInt() == 3, "the house adds everybody up: " + used);
        } finally {
            BudgetPlugin.policies = before;
        }
    }

    static final String GROUP = "-100123";

    /** What the family does with a line typed by {@code user} in the family's Telegram group. */
    static ByteArrayOutputStream inGroup(Channel ch, String user, String text) throws Exception {
        bus = new ByteArrayOutputStream();
        var sink = bus;
        ch.inbound(GROUP, user, text, null);
        var out = new ByteArrayOutputStream();
        for (JsonNode e : events(sink)) if (e.path("type").asText().startsWith("channel."))
            FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.MAPPER.readValue(e.toString(), KernelEvent.class)), out);
        JsonNode policy = published(out, "access.policy");
        if (policy != null) {
            KernelEvent ev = KernelEvent.MAPPER.readValue(policy.toString(), KernelEvent.class);
            check(!guard().intercept(ev, null), "the provider's policy goes on");
            ch.handle(ev);
        }
        for (JsonNode e : events(out)) if (e.path("type").asText().equals("owner.notify"))
            ch.handle(KernelEvent.MAPPER.readValue(e.toString(), KernelEvent.class));
        return out;
    }

    /** A family group tied to the space familia by the admin. */
    static Channel familyGroup() throws Exception {
        house();
        var ch = family("42");
        inGroup(ch, "42", "/espaco familia");
        return ch;
    }

    static void f3LinkGroup() throws Exception {
        house();
        var ch = family("42");
        inGroup(ch, "77", "/espaco familia");
        check(stampFor(ch.session(GROUP, "77")).isEmpty(), "a member ties no group");
        check(rec.shown.stream().anyMatch(x -> x.startsWith("text:77:") && x.contains("admin")), "she is told why, in private: " + rec.shown);
        inGroup(ch, "42", "/espaco obra");
        check(rec.shown.stream().anyMatch(x -> x.startsWith("text:42:") && x.contains("obra")), "the admin ties it");
        inGroup(ch, "42", "/espaco familia");
        check(stampFor(ch.session(GROUP, "77")).path("home").asText().equals("familia"), "now the family's group");
        check(rec.shown.stream().noneMatch(x -> x.startsWith("text:" + GROUP + ":") && x.contains("Pronto")),
                "the confirmation is never shown in the group: " + rec.shown);
        inGroup(ch, "42", "/espaco -");
        check(stampFor(ch.session(GROUP, "77")).isEmpty(), "untied: nobody there again");
    }

    static void f3SessionPerPerson() throws Exception {
        house();
        var alone = channel("42");                                             // no policy heard: as before
        check(alone.session(GROUP, "77").equals("tg-" + GROUP) && alone.session(GROUP, "42").equals("tg-" + GROUP), "no policy: one session per group");
        var ch = familyGroup();
        String ana = ch.session(GROUP, "77"), dono = ch.session(GROUP, "42");
        check(ana.equals("tg-" + GROUP + ":77") && dono.equals("tg-" + GROUP + ":42"), "one each: " + ana + " " + dono);
        check(ch.conversation(ana).equals(GROUP), "her answers go to the group");
        bus = new ByteArrayOutputStream();
        ch.inbound(GROUP, "77", "o que tem pro jantar?", null);
        check(published().stream().anyMatch(e -> e.path("type").asText().equals("chat.prompt") && e.path("sessionId").asText().equals(ana)),
                "her question goes in her session: " + published());
        ch.inbound(GROUP, "77", "/reset", null);
        String after = ch.session(GROUP, "77");
        check(after.startsWith(ana + "-") && ch.session(GROUP, "42").equals(dono), "her /reset resets only hers");
        check(stampFor(after).path("id").asText().equals("ana"), "and she is still Ana there");
    }

    static void v22NothingPersonalInGroup() throws Exception {
        var ch = familyGroup();
        String ana = ch.session(GROUP, "77"), pedro = ch.session(GROUP, "88"), dono = ch.session(GROUP, "42");
        check(ok(fs("{\"op\":\"write\",\"path\":\"exames.txt\",\"content\":\"glicose alta\"}", "tg-77")), "Ana's own file, in private");
        check(ok(ctx("context.save", "{\"scope\":\"journal\",\"content\":\"consulta com a dra. Lia\"}", "steward", "tg-77")), "her journal, in private");
        check(!ok(fs("{\"op\":\"read\",\"path\":\"exames.txt\"}", ana)), "in the group, not even her own file");
        check(!ok(fs("{\"op\":\"read\",\"path\":\"ana:exames.txt\"}", ana)), "not by naming her area");
        check(!ok(fs("{\"op\":\"read\",\"path\":\"exames.txt\"}", dono)), "nor the admin");
        check(!resultOf(ctx("context.search", "{\"query\":\"consulta\"}", ana)).toString().contains("Lia"), "her journal is not searched there");
        JsonNode status = resultOf(ctx("context.status", "{}", ana));
        check(!status.has("userProfile"), "no profile in the group: " + status);
        check(!ok(ctx("context.load", "{\"scope\":\"user\"}", ana)), "nor when asked");
        check(stampFor(pedro).isEmpty(), "Pedro is not in familia: nobody there");
        check(ok(fs("{\"op\":\"write\",\"path\":\"lista.txt\",\"content\":\"leite\",\"version\":\"new\"}", ana)), "'põe leite na lista'");
        check(Files.readString(home.resolve("areas/familia/lista.txt")).equals("leite"), "goes to the family's area");
        check(resultOf(fs("{\"op\":\"read\",\"path\":\"familia:lista.txt\"}", "tg-42")).asText().equals("leite"), "the admin reads it in private");
        check(refused("tool.plugin.install", dono) && refused("person.add", dono), "nothing guarded in the group, not even for the admin");
        check(!refused("tool.plugin.install", "tg-42"), "he does it in private");
    }

    /** Ana's recado to Gazolla as his channel shows it; returns its id. */
    static String recadoToDono(Channel ch) throws Exception {
        JsonNode r = fam("space.notify", "{\"to\":\"gazolla\",\"text\":\"o encanador vem às 14h\"}", "tg-77");
        check(ok(r), "sent: " + r);
        ch.handle(KernelEvent.MAPPER.readValue(published(famBus, "owner.notify").toString(), KernelEvent.class));
        return resultOf(r).path("id").asText();
    }

    /** What the family does with the channel's events (notice.ack, channel.*) on the bus now. */
    static ByteArrayOutputStream toFamily() throws Exception {
        var out = new ByteArrayOutputStream();
        for (JsonNode e : published())
            if (e.path("type").asText().equals("notice.ack"))
                FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.MAPPER.readValue(e.toString(), KernelEvent.class)), out);
        return out;
    }

    static void f4Seen() throws Exception {
        house();
        var ch = family("42");
        rec.shown.clear();
        String id = recadoToDono(ch);
        check(id.matches("[a-z0-9]{1,6}") && rec.shown.get(0).endsWith("/visto " + id), "with its /visto: " + rec.shown);
        bus = new ByteArrayOutputStream();
        ch.inbound("42", "42", "/visto " + id, null);
        var out = toFamily();
        JsonNode told = published(out, "owner.notify");
        check(told != null && payload(told).path("to").asText().equals("ana")
                && payload(told).path("text").asText().equals("Gazolla viu seu recado: \"o encanador vem às 14h\""), "Ana is told: " + events(out));
        bus = new ByteArrayOutputStream();
        ch.inbound("42", "42", "/visto " + id, null);
        check(published(toFamily(), "owner.notify") == null, "only the first time");
        String other = recadoToDono(ch);
        var ana = family("77");
        bus = new ByteArrayOutputStream();
        ana.inbound("77", "77", "/visto " + other, null);
        check(published(toFamily(), "owner.notify") == null, "only she who got it marks it seen");
    }

    static void f4Remind() throws Exception {
        house();
        var t0 = java.time.Instant.parse("2026-12-15T10:00:00Z");
        FamilyPlugin.clock = () -> t0;
        try {
            var ch = family("42");
            String id = recadoToDono(ch);
            var prompt = KernelEvent.withSession("chat.prompt", "{\"text\":\"oi\"}", "telegram", "tg-42");
            var out = new ByteArrayOutputStream();
            FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(prompt), out);
            check(published(out, "owner.notify") == null, "not before an hour");
            FamilyPlugin.clock = () -> t0.plusSeconds(3700);
            out = new ByteArrayOutputStream();
            FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withSession("chat.prompt", "{}", "telegram", "tg-42-ab12cd34")), out);
            JsonNode again = published(out, "owner.notify");
            check(again != null && payload(again).path("to").asText().equals("dono") && payload(again).path("ack").asText().equals(id)
                    && payload(again).path("text").asText().contains("Ainda não visto — Recado de Ana"), "brought up, after /reset too: " + events(out));
            out = new ByteArrayOutputStream();
            FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(prompt), out);
            check(published(out, "owner.notify") == null, "once");
            out = new ByteArrayOutputStream();
            FamilyPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withSession("chat.prompt", "{}", "telegram", "tg-77")), out);
            check(published(out, "owner.notify") == null, "not to anybody else");
        } finally {
            FamilyPlugin.clock = java.time.Instant::now;
        }
    }

    static void f4Voice() throws Exception {
        house();
        var ch = family("42");
        List<String> said = java.util.Collections.synchronizedList(new ArrayList<>());
        Path audio = Files.createTempFile("recado", ".mp3");
        ch.speakWith((text, lang) -> { said.add(text); return audio; });
        JsonNode r = fam("space.notify", "{\"to\":\"gazolla\",\"text\":\"traz pão\",\"voice\":true}", "tg-77");
        JsonNode note = published(famBus, "owner.notify");
        check(ok(r) && payload(note).path("voice").asBoolean(), "asked by voice: " + note);
        rec.shown.clear();
        ch.handle(KernelEvent.MAPPER.readValue(note.toString(), KernelEvent.class));
        for (int i = 0; i < 50 && rec.shown.stream().noneMatch(x -> x.startsWith("voice:")); i++) Thread.sleep(20);
        check(said.equals(List.of("Recado de Ana: traz pão")), "spoken: " + said);
        check(rec.shown.stream().anyMatch(x -> x.startsWith("text:42:")) && rec.shown.stream().anyMatch(x -> x.startsWith("voice:42")),
                "written and spoken, to him only: " + rec.shown);
    }

    static void f4List() throws Exception {
        house();
        var ch = family("42");
        recadoToDono(ch);
        JsonNode mine = resultOf(fam("recado.list", "{}", "tg-42"));
        check(mine.path("recados").size() == 1 && mine.path("recados").get(0).path("seen").isNull(), "his: " + mine);
        check(resultOf(fam("recado.list", "{}", "tg-77")).path("recados").size() == 1, "and the one she sent");
        check(resultOf(fam("recado.list", "{}", "tg-88")).path("recados").isEmpty(), "never Pedro's business");
        check(!ok(fam("recado.list", "{}", "tg-99")), "nobody: refused");
    }

    static void f1OneProvider() throws Exception {
        house();
        guard();
        check(!guard.intercept(policyEvent(), null), "the family's policy is believed");
        KernelEvent forged = KernelEvent.of("access.policy",
                "{\"principals\":[{\"id\":\"x\",\"guarded\":true,\"sessions\":[\"tg-77\"]}]}", "tool-weather");
        check(guard.intercept(forged, null), "another plugin's is dropped");
        check(refused("tool.plugin.install", "tg-77"), "and changes nothing");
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

    // ── F6: family-care and family-decide on the real stamp and the real person.list ──

    /** family-decide's answer to name(input) asked in session, as the kernel delivers it (Reach asks the real family). */
    static Object decide(String name, String input, String session) throws Exception {
        String payload = kernel(name, input, "assistant", session);
        if (payload == null) throw new AssertionError(name + " refused by the kernel in " + session + ": " + refusals);
        return DecidePlugin.run(name, KernelEvent.MAPPER.readTree(payload), session);
    }

    static void realPeople() throws Exception {
        DecidePlugin.file = home.resolve("data/family-decide.json");
        Reach.personList = (session, x) -> {
            try { return resultOf(fam("person.list", "{}", session)); } catch (Exception e) { throw new RuntimeException(e); }
        };
    }

    static void f6Reach() throws Exception {
        house();
        realPeople();
        String no = "";
        try { decide("decide.poll.create", "{\"question\":\"x\",\"mode\":\"privada\",\"people\":[\"pedro\"]}", "tg-77"); }
        catch (IllegalArgumentException e) { no = e.getMessage(); }
        check(no.contains("cannot reach"), "Ana → Pedro refused: " + no);
        no = "";
        try { decide("decide.poll.create", "{\"question\":\"x\",\"mode\":\"privada\",\"space\":\"obra\"}", "tg-77"); }
        catch (IllegalArgumentException e) { no = e.getMessage(); }
        check(no.contains("cannot reach"), "nor the obra, a space not hers: " + no);
        check(decide("decide.poll.create", "{\"question\":\"x\",\"mode\":\"privada\",\"people\":[\"Gazolla\"]}", "tg-77").toString().contains("enviada a 1"),
                "the owner, with whom she shares familia");
        check(Files.mismatch(SYSTEM.resolve("family-care/Reach.java"), SYSTEM.resolve("family-decide/Reach.java")) == -1,
                "family-care and family-decide reach people by the same rule (Reach.java is one file in both)");
    }

    static void f6SantaNeverLeaks() throws Exception {
        var ch = familyGroup();
        realPeople();
        rec.shown.clear();
        var out = new ByteArrayOutputStream();
        DecidePlugin.bus = out;
        String reply = decide("decide.santa.draw", "{\"name\":\"Natal\",\"people\":[\"dono\",\"ana\",\"pedro\"]}", "tg-42").toString();
        for (String name : List.of("Ana", "Pedro", "Gazolla")) check(!reply.contains(name), "the organizer is told nobody's pair: " + reply);
        int notices = 0;
        for (JsonNode e : events(out)) if (e.path("type").asText().equals("owner.notify")) {
            notices++;
            ch.handle(KernelEvent.MAPPER.readValue(e.toString(), KernelEvent.class));
        }
        check(notices == 3, "one notice per person: " + notices);
        check(rec.shown.stream().noneMatch(x -> x.contains(GROUP)), "nothing in the family group: " + rec.shown);
        var pairs = DecidePlugin.load().get("draws").get(0).path("pairs");
        java.util.Map<String, String> account = java.util.Map.of("dono", "42", "ana", "77", "pedro", "88"), name = java.util.Map.of("dono", "Gazolla", "ana", "Ana", "pedro", "Pedro");
        for (String giver : account.keySet()) {
            List<String> hers = rec.shown.stream().filter(x -> x.contains(":" + account.get(giver) + ":")).toList();
            check(hers.size() == 1 && hers.get(0).contains("**" + name.get(pairs.path(giver).asText()) + "**"), giver + " sees her own pair: " + hers);
            for (String other : account.keySet())
                if (!other.equals(giver)) check(!hers.get(0).contains("**" + name.get(pairs.path(other).asText()) + "**"), giver + " sees no other pair");
        }
        String no = "";
        try { decide("decide.santa.mine", "{}", ch.session(GROUP, "77")); }
        catch (IllegalArgumentException e) { no = e.getMessage(); }
        check(no.contains("private"), "'quem eu tirei?' in the group: refused: " + no);
        check(decide("decide.santa.mine", "{}", "tg-77").toString().contains(name.get(pairs.path("ana").asText())), "in private: hers");
    }

    // ── F7: a child ──────────────────────────────────────────────────────────────

    /** The house plus Bia (telegram:99), a child born 2017-03-10, in familia; the policy spread to ch. */
    static Channel withChild() throws Exception {
        house();
        var ch = family("42");
        check(ok(fam("person.add", "{\"name\":\"Bia\",\"channel\":\"telegram:99\",\"role\":\"crianca\"}", "tg-42")), "Bia added");
        check(ok(fam("person.update", "{\"id\":\"bia\",\"born\":\"2017-03-10\"}", "tg-42")), "her birthday");
        spread(ch);
        return ch;
    }

    static String lastRefusal() { return refusals.isEmpty() ? "" : refusals.get(refusals.size() - 1); }

    static void v24NoExternal() throws Exception {
        withChild();
        check(refused("tool.email.send", "tg-99"), "Bia: tool.email.send refused");
        check(lastRefusal().contains("external") && lastRefusal().contains("peça para Gazolla"), "why, and whom to ask: " + lastRefusal());
        for (String c : List.of("tool.gmail.send", "tool.gmail.reply"))
            check(refused(c, "tg-99"), c + " refused too");
        check(!refused("tool.gmail.search", "tg-99") && !refused("lists.add", "tg-99"), "what is not external goes on");
        check(!refused("tool.email.send", "tg-77"), "Ana, an adult, sends");
        check(refused("tool.plugin.install", "tg-99"), "and, as any member, nothing guarded");
    }

    static void v25GroupToo() throws Exception {
        var ch = withChild();
        inGroup(ch, "42", "/espaco familia");
        String bia = ch.session(GROUP, "99");
        check(stampFor(bia).path("id").asText().equals("bia"), "she is herself in the group");
        check(refused("tool.email.send", bia), "no e-mail from the group either");
        check(!refused("tool.email.send", ch.session(GROUP, "77")), "Ana's in the group: not limited by Bia's");
    }

    static void v26Web() throws Exception {
        withChild();
        check(!refused("tool.search.query", "tg-99"), "by default she searches (homework)");
        check(ok(fam("person.update", "{\"id\":\"bia\",\"deny\":[\"external\",\"web\"]}", "tg-42")), "the admin adds web");
        spread(null);
        check(refused("tool.search.query", "tg-99") && refused("tool.browser.fetch", "tg-99") && refused("tool.rss.fetch", "tg-99"), "no open internet now");
        check(!refused("tool.search.query", null), "a call with no conversation (a routine, a plugin) goes on");
    }

    static void v27Quiet() throws Exception {
        var ch = withChild();
        try {
            Channel.clock = () -> java.time.LocalTime.of(21, 30);
            bus = new ByteArrayOutputStream();
            ch.inbound("99", "99", "me conta uma história", null);
            check(published().stream().noneMatch(e -> e.path("type").asText().equals("chat.prompt"))
                    && rec.last().contains("🌙") && rec.last().contains("07:00"), "she waits: " + rec.last());
            ch.inbound("77", "77", "oi", null);
            check(published().stream().anyMatch(e -> e.path("type").asText().equals("chat.prompt")), "Ana talks");
            rec.shown.clear();
            ch.handle(KernelEvent.of("owner.notify", "{\"text\":\"escovar os dentes\",\"to\":\"bia\"}", "family-care"));
            check(rec.shown.stream().anyMatch(x -> x.startsWith("text:99:") && x.contains("escovar")), "a notice still reaches her: " + rec.shown);
            check(ok(fam("person.update", "{\"id\":\"bia\",\"quiet\":\"-\"}", "tg-42")), "the admin lifts it");
            spread(ch);
            bus = new ByteArrayOutputStream();
            ch.inbound("99", "99", "me conta uma história", null);
            check(published().stream().anyMatch(e -> e.path("type").asText().equals("chat.prompt")), "now she talks");
        } finally {
            Channel.clock = java.time.LocalTime::now;
        }
    }

    static void v28Guidance() throws Exception {
        withChild();
        JsonNode s = resultOf(ctx("context.status", "{}", "tg-99"));
        String g = s.path("guidance").asText();
        int age = java.time.Period.between(java.time.LocalDate.of(2017, 3, 10), java.time.LocalDate.now()).getYears();
        check(g.contains("Bia") && g.contains(age + " anos") && g.contains("Gazolla"), "her guidance: " + s);
        check(!resultOf(ctx("context.status", "{}", "tg-77")).has("guidance"), "Ana has none");
        check(ok(fam("person.update", "{\"id\":\"bia\",\"guardians\":[\"ana\"]}", "tg-42")), "Ana becomes her guardian");
        spread(null);
        check(resultOf(ctx("context.status", "{}", "tg-99")).path("guidance").asText().contains("Ana"), "at once, no restart");
        check(refused("tool.email.send", "tg-99") && lastRefusal().contains("peça para Ana"), "and the refusal names her: " + lastRefusal());
    }

    static void v29Rules() throws Exception {
        withChild();
        JsonNode r = fam("person.update", "{\"id\":\"bia\",\"guardians\":[\"pedro\"]}", "tg-42");
        check(!ok(r) && r.toString().contains("shares no space"), "Pedro shares no space with her: " + r);
        check(!ok(fam("person.update", "{\"id\":\"ana\",\"quiet\":\"22:00-06:00\"}", "tg-42")), "limits are a child's");
        check(!ok(fam("person.update", "{\"id\":\"bia\",\"quiet\":\"tarde\"}", "tg-42")), "quiet is HH:MM-HH:MM");
        check(refused("person.update", "tg-77") && refused("person.update", "tg-99"), "only an admin changes a person");
        check(!stampFor("tg-99").path("guarded").asBoolean(true), "she is never guarded");
        check(ok(fam("space.notify", "{\"to\":\"gazolla\",\"text\":\"a Bia quer mandar um e-mail para a professora\"}", "tg-99")),
                "her recado to her guardian goes");
    }

    // ── Runner ──────────────────────────────────────────────────────────────────

    interface Body  { void run() throws Exception; }
    interface Probe { boolean closed() throws Exception; }

    // ── F5: the vault, through the kernel's stamp ────────────────────────────

    /** A fresh vault store; the vault reads the real manifests (what each plugin declares). */
    static void vaultAt() throws Exception {
        Path v = Files.createTempDirectory("mk8vault");
        VaultPlugin.SECRETS_FILE = v.resolve("secrets.enc");
        VaultPlugin.KEY_FILE = v.resolve("vault.key");
        Accounts.root = KIWI;
    }

    /** The vault's reply to {@code op} asked by {@code source} in {@code session}, as the kernel delivers it. */
    static JsonNode vault(String op, String input, String source, String session) throws Exception {
        String payload = kernel(op, input, source, session);
        if (payload == null) throw new AssertionError(op + " refused by the kernel in " + session + ": " + refusals);
        var out = new ByteArrayOutputStream();
        VaultPlugin.handle(KernelEvent.MAPPER.writeValueAsString(
                KernelEvent.withCorrelation("capability.system." + op, payload, source, "c1", session)), out);
        lastVaultBus = out;
        return reply(out);
    }
    static ByteArrayOutputStream lastVaultBus;

    static JsonNode set(String key, String value, String session) throws Exception {
        return vault("secret.set", "{\"key\":\"" + key + "\",\"value\":\"" + value + "\"}", "telegram", session);
    }

    static JsonNode get(String key, String source, String session) throws Exception {
        return vault("secret.get", "{\"key\":\"" + key + "\"}", source, session);
    }

    static java.util.Map<String, String> stored() throws Exception {
        return VaultPlugin.loadFrom(VaultPlugin.SECRETS_FILE, VaultPlugin.key(VaultPlugin.KEY_FILE));
    }

    static final String MAIL = "email-sender-tool.client-1a2b3c4d", CAL = "my-calendar.client-1a2b3c4d";

    /** The installed manifests plus an optional plugin with an account of each person's own: the rule is any plugin's, not one's. */
    static void withOptionalPlugin() throws Exception {
        Path app = Files.createTempDirectory("mk8app");
        for (String dir : List.of("system", "tools"))
            try (var plugins = Files.list(KIWI.resolve(dir))) {
                for (Path manifest : plugins.map(p -> p.resolve("plugin.json")).filter(Files::isRegularFile).toList()) {
                    Path copy = app.resolve(dir).resolve(manifest.getParent().getFileName().toString());
                    Files.createDirectories(copy);
                    Files.copy(manifest, copy.resolve("plugin.json"));
                }
            }
        Files.createDirectories(app.resolve("system/my-calendar"));
        Files.writeString(app.resolve("system/my-calendar/plugin.json"),
                "{\"id\":\"my-calendar\",\"secrets\":[{\"key\":\"MY_CALENDAR_TOKEN\",\"account\":[\"pessoal\"]}]}");
        Accounts.root = app;
    }

    static void v16Calendar() throws Exception {
        house();
        vaultAt();
        withOptionalPlugin();
        check(ok(set("MY_CALENDAR_TOKEN", "pedro-token", "tg-88")), "Pedro signs in");
        check(stored().containsKey("MY_CALENDAR_TOKEN@pedro"), "his token is his: " + stored().keySet());
        check(resultOf(get("MY_CALENDAR_TOKEN", CAL, "tg-88")).asText().equals("pedro-token"), "the calendar reads his, for him");
        JsonNode ana = get("MY_CALENDAR_TOKEN", CAL, "tg-77");
        check(!ok(ana) && !reason(ana).contains("pedro"), "Ana gets none — never Pedro's: " + ana);
        check(!ok(get("MY_CALENDAR_TOKEN", CAL, "tg-42")), "nor the owner");
        check(!ok(get("MY_CALENDAR_TOKEN", CAL, null)), "nor a background tick (the owner's, not set)");
    }

    static void v18OwnAccount() throws Exception {
        house();
        vaultAt();
        check(ok(set("EMAIL_SMTP_PASSWORD", "dono-pass", "tg-42")), "the owner's account");
        check(stored().containsKey("EMAIL_SMTP_PASSWORD"), "the owner keeps the bare name, as before: " + stored().keySet());
        JsonNode ana = get("EMAIL_SMTP_PASSWORD", MAIL, "tg-77");
        check(!ok(ana) && reason(ana).contains("not connected"), "Ana has none yet — never the owner's: " + ana);
        JsonNode ask = vault("secret.request", "{\"key\":\"EMAIL_SMTP_PASSWORD\",\"prompt\":\"Senha de app:\"}", "assistant", "tg-77");
        check(ok(ask), "the assistant offers to connect hers: " + ask);
        JsonNode elicit = published(lastVaultBus, "secret.elicit");
        check(elicit != null && payload(elicit).path("prompt").asText().contains("apppasswords")
                && payload(elicit).path("sessionId").asText().equals("tg-77"), "with how to get it, in her conversation: " + elicit);
        check(ok(set("EMAIL_SMTP_PASSWORD", "ana-pass", "tg-77")), "she types it");
        check("ana-pass".equals(stored().get("EMAIL_SMTP_PASSWORD@ana")) && "dono-pass".equals(stored().get("EMAIL_SMTP_PASSWORD")), "hers apart");
        check(resultOf(get("EMAIL_SMTP_PASSWORD", MAIL, "tg-77")).asText().equals("ana-pass"), "Ana sends with hers");
        check(resultOf(get("EMAIL_SMTP_PASSWORD", MAIL, "tg-42")).asText().equals("dono-pass"), "the owner with his");
        check(resultOf(get("EMAIL_SMTP_PASSWORD", MAIL, null)).asText().equals("dono-pass"), "no conversation (gmail-watch): the owner's, as before");
        check(!ok(get("EMAIL_SMTP_PASSWORD", MAIL, "tg-88")), "Pedro has none");
        check(!ok(get("EMAIL_SMTP_PASSWORD", MAIL, "tg-999")), "a stranger has none");
    }

    static void v19Connections() throws Exception {
        house();
        vaultAt();
        withOptionalPlugin();
        set("EMAIL_SMTP_USERNAME", "ana@x.com", "tg-77");
        set("EMAIL_SMTP_PASSWORD", "ana-pass", "tg-77");
        set("EMAIL_SMTP_PASSWORD", "dono-pass", "tg-42");
        String ana = resultOf(vault("secret.connections", "{}", "assistant", "tg-77")).asText();
        check(ana.contains("✅ email-sender-tool") && ana.contains("✅ gmail") && ana.contains("⬜ my-calendar"), "hers: " + ana);
        check(!ana.contains("ana-pass") && !ana.contains("ana@x.com"), "never values");
        String pedro = resultOf(vault("secret.connections", "{}", "assistant", "tg-88")).asText();
        check(!pedro.contains("✅"), "Pedro's are his (none): " + pedro);
        String dono = resultOf(vault("secret.connections", "{}", "assistant", "tg-42")).asText();
        check(dono.contains("⬜ email-sender-tool"), "the owner set only a password, not connected: " + dono);
        check(ok(vault("secret.forget", "{\"plugin\":\"email-sender-tool\"}", "assistant", "tg-77")), "Ana disconnects her e-mail");
        check(!stored().containsKey("EMAIL_SMTP_PASSWORD@ana") && !stored().containsKey("EMAIL_SMTP_USERNAME@ana"), "hers gone");
        check("dono-pass".equals(stored().get("EMAIL_SMTP_PASSWORD")), "the owner's untouched");
    }

    static void v20NoSuffix() throws Exception {
        house();
        vaultAt();
        set("EMAIL_SMTP_PASSWORD", "pedro-pass", "tg-88");
        check(!ok(get("EMAIL_SMTP_PASSWORD@pedro", MAIL, "tg-77")), "read Pedro's by name: refused");
        check(!ok(set("EMAIL_SMTP_PASSWORD@pedro", "x", "tg-77")), "write it: refused");
        check(!ok(vault("secret.request", "{\"key\":\"EMAIL_SMTP_PASSWORD@pedro\",\"prompt\":\"?\"}", "assistant", "tg-77")), "ask for it: refused");
        check(!ok(vault("secret.has", "{\"key\":\"EMAIL_SMTP_PASSWORD@pedro\"}", MAIL, "tg-77")), "even whether it exists");
        check("pedro-pass".equals(stored().get("EMAIL_SMTP_PASSWORD@pedro")) && stored().size() == 1, "his is untouched: " + stored().keySet());
    }

    static void v21Declared() throws Exception {
        house();
        vaultAt();
        set("BRAVE_API_KEY", "house-brave", "tg-42");
        JsonNode other = get("BRAVE_API_KEY", MAIL, "tg-42");
        check(!ok(other) && reason(other).contains("did not declare"), "the e-mail tool never reads the search key: " + other);
        check(resultOf(get("BRAVE_API_KEY", "tool-search.client-1a2b3c4d", "tg-77")).asText().equals("house-brave"), "the search tool does, for anyone");
        check(!ok(get("BRAVE_API_KEY", "kernel-client-1a2b3c4d", null)), "an unknown caller does not");
        // Two plugins declaring one key with different accounts: the vault refuses it (the installer refuses to install it).
        Path apps = Files.createTempDirectory("mk8accts");
        Files.createDirectories(apps.resolve("tools/a"));
        Files.createDirectories(apps.resolve("tools/b"));
        Files.writeString(apps.resolve("tools/a/plugin.json"), "{\"id\":\"a\",\"secrets\":[{\"key\":\"K\",\"account\":[\"pessoal\"]}]}");
        Files.writeString(apps.resolve("tools/b/plugin.json"), "{\"id\":\"b\",\"secrets\":[{\"key\":\"K\"}]}");
        Accounts.root = apps;
        JsonNode both = get("K", "a.client-1", "tg-77");
        check(!ok(both) && !ok(set("K", "v", "tg-42")), "conflicting declarations: refused both ways: " + both);
        Accounts.root = KIWI;
    }

    static void f5HouseKey() throws Exception {
        house();
        vaultAt();
        JsonNode ana = set("BRAVE_API_KEY", "x", "tg-77");
        check(!ok(ana) && reason(ana).contains("house"), "Ana cannot set the house's search key: " + ana);
        check(!ok(vault("secret.request", "{\"key\":\"BRAVE_API_KEY\",\"prompt\":\"?\"}", "assistant", "tg-77")), "nor be asked for it");
        check(!ok(set("BRAVE_API_KEY", "x", "tg-999")), "nor a stranger");
        check(ok(set("BRAVE_API_KEY", "y", "tg-42")), "the admin can");
        check(ok(set("OTHER_KEY", "z", null)), "and a plugin without a conversation, as always");
        check(stored().keySet().equals(Set.of("BRAVE_API_KEY", "OTHER_KEY")), "only those: " + stored().keySet());
    }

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
