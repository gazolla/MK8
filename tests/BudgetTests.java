///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../projects/t-kiwi/system/budget/BudgetPlugin.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;

/**
 * BudgetTests — daily limits and capability allow-lists (system/budget).
 *
 * Run from anywhere:   jbang tests/BudgetTests.java
 * The plugin runs in-process with the real policies from its plugin.json and a throw-away state file.
 */
public class BudgetTests {

    static int passed = 0, failed = 0;
    static final Path PLUGIN_DIR = Path.of(System.getProperty("user.dir")).resolve("projects/t-kiwi/system/budget");

    public static void main(String[] args) throws Exception {
        BudgetPlugin.configure(KernelEvent.MAPPER.readTree(PLUGIN_DIR.resolve("plugin.json").toFile()).path("budget"));

        test("a subject without a policy is unlimited",                 BudgetTests::unlimited);
        test("daily limit: spends until the limit, then refuses",       BudgetTests::dailyLimit);
        test("a refused request spends nothing",                        BudgetTests::refusalSpendsNothing);
        test("capabilities outside the allow-list are refused",         BudgetTests::allowList);
        test("usage resets on a new day and survives a restart",        BudgetTests::newDayAndRestart);
        test("status shows limits, usage and allowed capabilities",     BudgetTests::status);
        test("approval: request notifies the owner, is deduplicated",   BudgetTests::approvalRequest);
        test("approval: outside the allow-list needs a granted approval", BudgetTests::approvalNeeded);
        test("approval: only grantors decide; the asker cannot",       BudgetTests::approvalGrantors);
        test("approval: covers that exact DAG, once",                   BudgetTests::approvalExactOnce);
        test("approval: denied and expired ones never pass",            BudgetTests::approvalDeniedExpired);
        test("creation: a used approval grants the new capability",     BudgetTests::creationGrants);
        test("creation: grants only for new names in a creation DAG",   BudgetTests::creationGrantRules);
        test("creation: additive only (overwrite refused)",             BudgetTests::creationAdditiveOnly);
        test("approval: only the asker runs its DAG (not the relayer)", BudgetTests::onlyAskerRuns);
        test("inform: a short note to the owner, a few per day",       BudgetTests::informDaily);
        test("creation kit: up to 3 creations, one approval, all granted", BudgetTests::creationKit);
        test("standing: pinned tasks pass without an approval per DAG", BudgetTests::standingPins);
        test("standing: request rules (until, pins, never, no DAG run)", BudgetTests::standingRules);
        test("standing: expires after until; revoke ends it at once",  BudgetTests::standingEnds);
        test("inform: empty or long text refused, nothing spent",      BudgetTests::informRefused);
        test("inform: a routine's note is signed by and counted for its owner", BudgetTests::informForRoutine);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void unlimited() throws Exception {
        fresh();
        for (int i = 0; i < 50; i++)
            check(authorize("assistant", "{\"workflow\":1,\"tasks\":9}", "[\"tool.email.send\"]").path("allowed").asBoolean(),
                    "assistant has no policy");
    }

    static void dailyLimit() throws Exception {
        fresh();
        int limit = BudgetPlugin.policies.get("steward").daily().get("cycle");
        for (int i = 1; i <= limit; i++) {
            JsonNode r = authorize("steward", "{\"cycle\":1}", "[]");
            check(r.path("allowed").asBoolean(), "cycle " + i + " allowed");
            check(r.path("remaining").path("cycle").asInt() == limit - i, "remaining counts down: " + r);
        }
        JsonNode r = authorize("steward", "{\"cycle\":1}", "[]");
        check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains("daily cycle limit"), "limit reached: " + r);
    }

    static void refusalSpendsNothing() throws Exception {
        fresh();
        int tasks = BudgetPlugin.policies.get("steward").daily().get("tasks");
        check(!authorize("steward", "{\"workflow\":1,\"tasks\":" + (tasks + 1) + "}", "[]").path("allowed").asBoolean(),
                "too many tasks refused");
        JsonNode r = authorize("steward", "{\"workflow\":1,\"tasks\":1}", "[]");
        check(r.path("allowed").asBoolean(), "a fitting request still passes: " + r);
        int wf = BudgetPlugin.policies.get("steward").daily().get("workflow");
        check(r.path("remaining").path("workflow").asInt() == wf - 1, "the refused one spent no workflow: " + r);
    }

    static void allowList() throws Exception {
        fresh();
        check(authorize("steward", "{\"workflow\":1}", "[\"agent.research\",\"tool.search.query\"]").path("allowed").asBoolean(),
                "reversible capabilities allowed");
        check(authorize("steward", "{\"workflow\":1}", "[\"tool.filesystem.op\"]").path("allowed").asBoolean(),
                "filesystem writes allowed: they land in the steward's own scratch");
        for (String irreversible : new String[]{"tool.email.send", "agent.write", "tool.workspace.promote", "agent.create"}) {
            JsonNode r = authorize("steward", "{\"workflow\":1}", "[\"agent.research\",\"" + irreversible + "\"]");
            check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains(irreversible), irreversible + " refused: " + r);
        }
        var p = new BudgetPlugin.Policy(java.util.Map.of(), java.util.List.of("tool.search.*"), false);
        check(p.allows("tool.search.query"), "wildcard prefix matches");
        check(!p.allows("tool.wikipedia.lookup"), "wildcard does not widen to other tools");
    }

    static void newDayAndRestart() throws Exception {
        fresh();
        BudgetPlugin.today = () -> LocalDate.of(2026, 11, 29);
        int limit = BudgetPlugin.policies.get("steward").daily().get("workflow");
        for (int i = 0; i < limit; i++) authorize("steward", "{\"workflow\":1}", "[]");
        check(!authorize("steward", "{\"workflow\":1}", "[]").path("allowed").asBoolean(), "exhausted today");
        // "Restart": nothing in memory; the state file is all there is.
        check(!authorize("steward", "{\"workflow\":1}", "[]").path("allowed").asBoolean(), "still exhausted after a restart");
        BudgetPlugin.today = () -> LocalDate.of(2026, 11, 30);
        check(authorize("steward", "{\"workflow\":1}", "[]").path("allowed").asBoolean(), "a new day starts fresh");
        BudgetPlugin.today = LocalDate::now;
    }

    static void status() throws Exception {
        fresh();
        authorize("steward", "{\"cycle\":2}", "[]");
        JsonNode s = ok(call("status", "{\"subject\":\"steward\"}")).path("subjects").path("steward");
        check(s.path("usedToday").path("cycle").asInt() == 2, "usage shown: " + s);
        check(s.path("daily").path("workflow").asInt() > 0, "limits shown");
        check(s.path("capabilities").toString().contains("agent.research"), "allow-list shown");
        check(s.path("inputs").isMissingNode(), "no catalog: no inputs");
        BudgetPlugin.catalogSchemas = () -> java.util.Map.of("tool.crypto.quote", KernelEvent.MAPPER.createObjectNode()
                .<com.fasterxml.jackson.databind.node.ObjectNode>set("required", KernelEvent.MAPPER.createArrayNode().add("query"))
                .set("properties", KernelEvent.MAPPER.createObjectNode().set("query",
                        KernelEvent.MAPPER.createObjectNode().put("type", "string").put("description", "Currency pair (e.g. BTC/USD)"))),
                "tool.email.send", KernelEvent.MAPPER.createObjectNode());
        s = ok(call("status", "{\"subject\":\"steward\"}")).path("subjects").path("steward");
        check(s.path("inputs").path("tool.crypto.quote").path("query*").asText().equals("Currency pair (e.g. BTC/USD)"),
                "an allowed capability's input fields, required marked: " + s.path("inputs"));
        check(s.path("inputs").size() == 1, "only allowed capabilities the catalog describes: " + s.path("inputs"));
        BudgetPlugin.catalogSchemas = java.util.Map::of;
    }

    static final String MAIL_DAG = "{\"tasks\":[{\"id\":\"m\",\"capability\":\"tool.email.send\",\"input\":{\"emaildestino\":\"dono@example.com\",\"titulo\":\"Post\"}}]}";

    static void approvalRequest() throws Exception {
        fresh();
        var bus = new ByteArrayOutputStream();
        JsonNode a = ok(callAs("approval.request", "steward", "{\"dag\":" + MAIL_DAG + ",\"summary\":\"Enviar o post por e-mail\"}", bus));
        check(a.path("status").asText().equals("pending") && a.path("subject").asText().equals("steward"), "pending for the asker: " + a);
        String notify = published(bus, "owner.notify");
        check(notify.contains("Enviar o post por e-mail") && notify.contains(a.path("approvalId").asText()), "owner notified: " + notify);
        JsonNode again = ok(callAs("approval.request", "steward", "{\"dag\":" + MAIL_DAG + ",\"summary\":\"outra vez\"}", null));
        check(again.path("approvalId").asText().equals(a.path("approvalId").asText()), "same pending DAG → same request");
        check(ok(callAs("approval.list", "assistant", "{\"status\":\"pending\"}", null)).size() == 1, "one pending");
    }

    static void approvalNeeded() throws Exception {
        fresh();
        JsonNode r = authorizeDag("steward", MAIL_DAG, null);
        check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains("approval"), "needs approval: " + r);
    }

    static void approvalGrantors() throws Exception {
        fresh();
        JsonNode grantorReq = callAs("approval.request", "assistant",
                "{\"dag\":" + MAIL_DAG + ",\"summary\":\"self request\"}", null);
        check(grantorReq.path("type").asText().equals("capability.error")
                && grantorReq.toString().contains("grantor"), "grantor cannot request approval for itself: " + grantorReq);
        JsonNode grantorStanding = callAs("approval.request", "assistant", AGREEMENT, null);
        check(grantorStanding.path("type").asText().equals("capability.error")
                && grantorStanding.toString().contains("grantor"), "grantor cannot request standing agreement: " + grantorStanding);
        String id = request(MAIL_DAG);
        JsonNode self = callAs("approval.decide", "steward", "{\"approvalId\":\"" + id + "\",\"decision\":\"grant\"}", null);
        check(self.path("type").asText().equals("capability.error"), "the steward cannot approve itself: " + self);
        var bus = new ByteArrayOutputStream();
        JsonNode d = ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + id + "\",\"decision\":\"grant\"}", bus));
        check(d.path("status").asText().equals("granted"), "granted: " + d);
        check(published(bus, "approval.decided").contains("granted"), "approval.decided published");
        check(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + id + "\",\"decision\":\"deny\"}", null)
                .path("type").asText().equals("capability.error"), "decided only once");
    }

    static void approvalExactOnce() throws Exception {
        fresh();
        String id = request(MAIL_DAG);
        ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + id + "\",\"decision\":\"grant\"}", null));
        String other = MAIL_DAG.replace("Post", "Outro assunto");
        JsonNode r = authorizeDag("steward", other, id);
        check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains("differs"), "another DAG refused: " + r);
        JsonNode reordered = KernelEvent.MAPPER.readTree("{\"tasks\":[{\"input\":{\"titulo\":\"Post\",\"emaildestino\":\"dono@example.com\"},\"capability\":\"tool.email.send\",\"id\":\"m\"}]}");
        r = authorizeDag("steward", reordered.toString(), id);
        check(r.path("allowed").asBoolean(), "the same DAG, keys reordered, passes: " + r);
        r = authorizeDag("steward", MAIL_DAG, id);
        check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains("used"), "one execution only: " + r);
        check(authorizeDag("researcher", MAIL_DAG, null).path("allowed").asBoolean(), "a subject without a policy needs no approval");
    }

    static void approvalDeniedExpired() throws Exception {
        fresh();
        String denied = request(MAIL_DAG);
        ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + denied + "\",\"decision\":\"deny\"}", null));
        check(authorizeDag("steward", MAIL_DAG, denied).path("reason").asText().contains("denied"), "denied never passes");
        var t0 = java.time.Instant.parse("2026-11-29T10:00:00Z");
        BudgetPlugin.now = () -> t0;
        String pending = request(MAIL_DAG.replace("Post", "P2"));
        BudgetPlugin.now = () -> t0.plusSeconds(49 * 3600);
        check(ok(callAs("approval.list", "assistant", "{\"status\":\"expired\"}", null)).size() == 1, "pending expired after 48h");
        BudgetPlugin.now = () -> t0;
        String granted = request(MAIL_DAG.replace("Post", "P3"));
        ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + granted + "\",\"decision\":\"grant\"}", null));
        BudgetPlugin.now = () -> t0.plusSeconds(25 * 3600);
        check(authorizeDag("steward", MAIL_DAG.replace("Post", "P3"), granted).path("reason").asText().contains("expired"),
                "an unused grant expires after 24h");
        BudgetPlugin.now = java.time.Instant::now;
        check(!pending.isEmpty(), "ids");
    }

    static final String CREATE_DAG = "{\"tasks\":[{\"id\":\"create\",\"capability\":\"agent.create\",\"input\":{\"type\":\"tool\",\"name\":\"crypto-report-tool\",\"spec\":\"tool.crypto.report\"}}]}";
    static final String USE_DAG = "{\"tasks\":[{\"id\":\"r\",\"capability\":\"tool.crypto.report\",\"input\":{\"coin\":\"btc\"}}]}";

    static void creationGrants() throws Exception {
        fresh();
        BudgetPlugin.catalogNames = () -> java.util.Set.of("tool.crypto.quote", "agent.research");
        JsonNode before = authorizeDag("steward", USE_DAG, null);
        check(!before.path("allowed").asBoolean(), "the new tool needs approval before it exists: " + before);
        var bus = new ByteArrayOutputStream();
        JsonNode a = ok(callAs("approval.request", "steward",
                "{\"dag\":" + CREATE_DAG + ",\"summary\":\"Criar relatório de cripto\",\"grants\":\"tool.crypto.report\"}", bus));
        check(a.path("grants").toString().contains("tool.crypto.report"), "grants kept on the request: " + a);
        check(published(bus, "owner.notify").contains("tool.crypto.report"), "the owner is told what will be granted");
        String id = a.path("approvalId").asText();
        check(!authorizeDag("steward", USE_DAG, null).path("allowed").asBoolean(), "a pending grant gives nothing");
        ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + id + "\",\"decision\":\"grant\"}", null));
        check(!authorizeDag("steward", USE_DAG, null).path("allowed").asBoolean(), "granted but not yet run: still nothing");
        check(authorizeDag("steward", CREATE_DAG, id).path("allowed").asBoolean(), "the creation runs with its approval");
        JsonNode after = authorizeDag("steward", USE_DAG, null);
        check(after.path("allowed").asBoolean(), "the created capability is now allowed on its own: " + after);
        BudgetPlugin.catalogNames = () -> java.util.Set.of("tool.crypto.quote", "agent.research", "tool.crypto.report");  // installed
        JsonNode s = ok(call("status", "{\"subject\":\"steward\"}")).path("subjects").path("steward");
        check(s.path("created").toString().contains("tool.crypto.report") && s.path("capabilities").toString().contains("tool.crypto.report"),
                "status shows it: " + s);
        check(!authorizeDag("steward", MAIL_DAG, null).path("allowed").asBoolean(), "nothing else was widened");
        check(authorizeDag("assistant", USE_DAG, null).path("allowed").asBoolean(), "other subjects unaffected");
        // The creation ran but failed: the catalog does not list it, so status says it is not created.
        BudgetPlugin.catalogNames = () -> java.util.Set.of("tool.crypto.quote");
        s = ok(call("status", "{\"subject\":\"steward\"}")).path("subjects").path("steward");
        check(!s.has("created") && s.path("notCreated").toString().contains("tool.crypto.report"), "a failed creation is not 'created': " + s);
        BudgetPlugin.catalogNames = () -> java.util.Set.of("tool.crypto.quote", "tool.crypto.report");
        s = ok(call("status", "{\"subject\":\"steward\"}")).path("subjects").path("steward");
        check(s.path("created").toString().contains("tool.crypto.report") && !s.has("notCreated"), "installed: created: " + s);
    }

    static void creationGrantRules() throws Exception {
        fresh();
        BudgetPlugin.catalogNames = () -> java.util.Set.of("tool.email.send");
        JsonNode r = callAs("approval.request", "steward", "{\"dag\":" + MAIL_DAG + ",\"summary\":\"x\",\"grants\":\"tool.new.thing\"}", null);
        check(r.path("type").asText().equals("capability.error") && r.toString().contains("creates"), "no grants without a creation task: " + r);
        r = callAs("approval.request", "steward", "{\"dag\":" + CREATE_DAG + ",\"summary\":\"x\",\"grants\":\"tool.email.send\"}", null);
        check(r.path("type").asText().equals("capability.error") && r.toString().contains("already exists"), "an existing capability is never granted: " + r);
        r = callAs("approval.request", "steward", "{\"dag\":" + CREATE_DAG + ",\"summary\":\"x\",\"grants\":\"system.plugin.stop\"}", null);
        check(r.path("type").asText().equals("capability.error") && r.toString().contains("tool.* or agent.*"), "only tool.*/agent.* names: " + r);
        BudgetPlugin.catalogNames = () -> { throw new IllegalStateException("kernel down"); };
        r = callAs("approval.request", "steward", "{\"dag\":" + CREATE_DAG + ",\"summary\":\"x\",\"grants\":[\"tool.crypto.report\"]}", null);
        check(r.path("type").asText().equals("capability.error") && r.toString().contains("catalog"), "no catalog → grants refused: " + r);
        BudgetPlugin.catalogNames = () -> java.util.Set.of();
        check(ok(callAs("approval.request", "steward", "{\"dag\":" + CREATE_DAG + ",\"summary\":\"x\",\"grants\":[\"tool.crypto.report\"]}", null))
                .path("grants").size() == 1, "array form accepted");
    }

    static void onlyAskerRuns() throws Exception {
        fresh();
        String id = request(MAIL_DAG);
        check(!authorizeDag("assistant", MAIL_DAG, null).path("allowed").asBoolean(), "pending: the assistant may not run it");
        ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + id + "\",\"decision\":\"grant\"}", null));
        JsonNode r = authorizeDag("assistant", MAIL_DAG, null);
        check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains("only steward"), "granted: still the steward's: " + r);
        check(authorizeDag("steward", MAIL_DAG, id).path("allowed").asBoolean(), "the steward runs it");
        check(authorizeDag("assistant", MAIL_DAG, null).path("allowed").asBoolean(), "once used, the DAG is anyone's again");
    }

    static void creationAdditiveOnly() throws Exception {
        fresh();
        BudgetPlugin.catalogNames = () -> java.util.Set.of();
        String overwrite = CREATE_DAG.replace("\"type\":\"tool\"", "\"type\":\"tool\",\"overwrite\":true");
        JsonNode r = callAs("approval.request", "steward", "{\"dag\":" + overwrite + ",\"summary\":\"substituir\"}", null);
        check(r.path("type").asText().equals("capability.error") && r.toString().contains("additive"), "request refused: " + r);
        JsonNode a = authorizeDag("steward", overwrite, null);
        check(!a.path("allowed").asBoolean() && a.path("reason").asText().contains("additive"), "authorize refuses it too: " + a);
        check(authorizeDag("assistant", overwrite, null).path("allowed").asBoolean(), "a subject without additiveOnly may");
    }

    static String request(String dag) throws Exception {
        return ok(callAs("approval.request", "steward", "{\"dag\":" + dag + ",\"summary\":\"teste\"}", null)).path("approvalId").asText();
    }

    static JsonNode authorizeDag(String subject, String dag, String approvalId) throws Exception {
        JsonNode d = KernelEvent.MAPPER.readTree(dag);
        var caps = KernelEvent.MAPPER.createArrayNode();
        d.path("tasks").forEach(t -> caps.add(t.path("capability").asText()));
        var in = KernelEvent.MAPPER.createObjectNode();
        in.put("subject", subject);
        in.set("spend", KernelEvent.MAPPER.readTree("{\"workflow\":1,\"tasks\":1}"));
        in.set("capabilities", caps);
        in.set("dag", d);
        if (approvalId != null) in.put("approvalId", approvalId);
        return ok(call("authorize", in.toString()));
    }

    static String published(ByteArrayOutputStream bus, String type) throws Exception {
        var in = new ByteArrayInputStream(bus.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().equals(type)) return e.path("payload").asText();
        }
        return "";
    }

    static void informDaily() throws Exception {
        fresh();
        int limit = BudgetPlugin.policies.get("steward").daily().get("notify");
        for (int i = 1; i <= limit; i++) {
            var bus = new ByteArrayOutputStream();
            JsonNode r = ok(inform("steward", "O preço caiu 12%.", bus));
            check(r.path("sent").asBoolean(), "note " + i + " sent: " + r);
            String notify = published(bus, "owner.notify");
            check(notify.contains("📌 steward: O preço caiu 12%."), "prefixed with the sender: " + notify);
        }
        var bus = new ByteArrayOutputStream();
        JsonNode r = ok(inform("steward", "mais um", bus));
        check(!r.path("sent").asBoolean() && r.path("reason").asText().contains("notify"), "over the limit: " + r);
        check(published(bus, "owner.notify").isEmpty(), "nothing shown past the limit");
        JsonNode st = ok(call("status", "{\"subject\":\"steward\"}"));
        check(st.toString().contains("notify"), "status shows the notes spent: " + st);
        check(ok(inform("someone-else", "oi", null)).path("sent").asBoolean(), "no policy → unlimited");
    }

    static void informRefused() throws Exception {
        fresh();
        check(inform("steward", "  ", null).path("type").asText().equals("capability.error"), "empty refused");
        check(inform("steward", "x".repeat(501), null).path("type").asText().equals("capability.error"), "over 500 chars refused");
        int limit = BudgetPlugin.policies.get("steward").daily().get("notify");
        for (int i = 1; i <= limit; i++)
            check(ok(inform("steward", "ok", null)).path("sent").asBoolean(), "refusals spent nothing: note " + i + " still sent");
    }

    /** A reminder routine runs owner.inform through the workflow engine: the note is its owner's, not "workflow"'s. */
    static void informForRoutine() throws Exception {
        fresh();
        var bus = new ByteArrayOutputStream();
        BudgetPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.owner.inform",
                KernelEvent.MAPPER.writeValueAsString(Map.of("name", "owner.inform", "input", Map.of("text", "⏰ Lembrete: comprar pão"),
                        "onBehalfOf", "steward")), "workflow", "c1", "s1")), bus);
        check(published(bus, "owner.notify").contains("📌 steward: ⏰ Lembrete: comprar pão"), "signed by the owner: " + published(bus, "owner.notify"));
        check(ok(call("status", "{\"subject\":\"steward\"}")).toString().contains("notify"), "counted for the owner");
        var forged = new ByteArrayOutputStream();
        BudgetPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.owner.inform",
                KernelEvent.MAPPER.writeValueAsString(Map.of("name", "owner.inform", "input", Map.of("text", "oi"),
                        "onBehalfOf", "steward")), "researcher", "c2", "s1")), forged);
        check(published(forged, "owner.notify").contains("📌 researcher: oi"), "only the workflow engine may speak for another");
    }

    static void creationKit() throws Exception {
        fresh();
        BudgetPlugin.catalogNames = () -> java.util.Set.of("tool.crypto.quote", "agent.research");
        String kit = """
                {"tasks":[
                  {"id":"create1","capability":"agent.create","input":{"type":"tool","name":"fx-rate-tool","spec":"tool.fx.rate"}},
                  {"id":"create2","capability":"agent.create","input":{"type":"tool","name":"flight-price-tool","spec":"tool.flight.price, reads FLIGHTS_API_KEY"}},
                  {"id":"create3","capability":"agent.create","input":{"type":"tool","name":"trip-budget-tool","spec":"tool.trip.budget"}}]}""";
        var bus = new ByteArrayOutputStream();
        JsonNode a = ok(callAs("approval.request", "steward", "{\"dag\":" + kit
                + ",\"summary\":\"Criar 3 ferramentas; a de passagens usa a chave FLIGHTS_API_KEY\",\"grants\":\"tool.fx.rate, tool.flight.price, tool.trip.budget\"}", bus));
        check(a.path("grants").size() == 3, "three grants on one request: " + a.path("grants"));
        String notify = published(bus, "owner.notify");
        check(notify.contains("FLIGHTS_API_KEY") && notify.contains("tool.trip.budget"), "the owner sees the key and every tool: " + notify);
        String id = a.path("approvalId").asText();
        ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + id + "\",\"decision\":\"grant\"}", null));
        JsonNode run = authorize("steward", "{\"workflow\":1,\"tasks\":3}", "[\"agent.create\"]");
        check(!run.path("allowed").asBoolean(), "creation is outside the list without the approval");
        JsonNode r = authorizeDag("steward", kit, id);
        check(r.path("allowed").asBoolean(), "the approved kit runs once: " + r);
        for (String cap : java.util.List.of("tool.fx.rate", "tool.flight.price", "tool.trip.budget")) {
            String use = "{\"tasks\":[{\"id\":\"u\",\"capability\":\"" + cap + "\",\"input\":{}}]}";
            check(authorizeDag("steward", use, null).path("allowed").asBoolean(), cap + " usable on its own afterwards");
        }
        String noCreator = "{\"tasks\":[{\"id\":\"x\",\"capability\":\"agent.research\",\"input\":{}}]}";
        check(callAs("approval.request", "steward", "{\"dag\":" + noCreator + ",\"summary\":\"s\",\"grants\":\"tool.other.thing\"}", null)
                .path("type").asText().equals("capability.error"), "grants still need a creation DAG");
    }

    static final String AGREEMENT = """
            {"summary":"Até 2026-12-24: entregar em workspace/dolar-natal/","until":"2026-12-24",
             "standing":[{"capability":"tool.workspace.promote","pins":{"agent":"steward","target":"dolar-natal/*"}}]}""";

    static String promoteDag(String target) {
        return "{\"tasks\":[{\"id\":\"p\",\"capability\":\"tool.workspace.promote\",\"input\":{\"agent\":\"steward\","
                + "\"path\":\"dolar-natal/entregavel.md\",\"target\":\"" + target + "\"}}]}";
    }

    /** Requests the agreement as the steward and grants it as the assistant; returns its id. */
    static String grantAgreement(String body) throws Exception {
        BudgetPlugin.today = () -> java.time.LocalDate.of(2026, 12, 3);
        var bus = new ByteArrayOutputStream();
        JsonNode a = ok(callAs("approval.request", "steward", body, bus));
        check(a.path("status").asText().equals("pending") && a.has("standing") && !a.has("dag"), "pending agreement: " + a);
        check(published(bus, "owner.notify").contains("combinado"), "the owner is told: " + published(bus, "owner.notify"));
        String id = a.path("approvalId").asText();
        check(!authorizeDag("steward", promoteDag("dolar-natal/e.md"), null).path("allowed").asBoolean(), "pending gives nothing");
        JsonNode d = ok(callAs("approval.decide", "assistant", "{\"approvalId\":\"" + id + "\",\"decision\":\"grant\"}", null));
        check(d.path("status").asText().equals("granted") && d.path("expiresAt").asText().startsWith("2026-12-2"), "granted until the date: " + d);
        return id;
    }

    static void standingPins() throws Exception {
        fresh();
        BudgetPlugin.now = () -> java.time.Instant.parse("2026-12-03T10:00:00Z");      // the agreement ends on a fixed day
        grantAgreement(AGREEMENT);
        check(authorizeDag("steward", promoteDag("dolar-natal/entregavel-2026-12-03.md"), null).path("allowed").asBoolean(), "pinned prefix passes");
        check(authorizeDag("steward", promoteDag("dolar-natal/sub/x.md"), null).path("allowed").asBoolean(), "deeper under the prefix passes");
        JsonNode r = authorizeDag("steward", promoteDag("outra-pasta/x.md"), null);
        check(!r.path("allowed").asBoolean() && r.path("reason").asText().contains("approval"), "another folder refused: " + r);
        check(!authorizeDag("steward", promoteDag("dolar-natal/../segredo.md"), null).path("allowed").asBoolean(), "'..' never matches a prefix");
        String noTarget = "{\"tasks\":[{\"id\":\"p\",\"capability\":\"tool.workspace.promote\",\"input\":{\"agent\":\"steward\",\"path\":\"dolar-natal/e.md\"}}]}";
        check(!authorizeDag("steward", noTarget, null).path("allowed").asBoolean(), "a pinned field left out does not match");
        String otherAgent = promoteDag("dolar-natal/x.md").replace("\"agent\":\"steward\"", "\"agent\":\"writer\"");
        check(!authorizeDag("steward", otherAgent, null).path("allowed").asBoolean(), "exact pin: another agent refused");
        String overwrite = promoteDag("dolar-natal/x.md").replace("\"agent\"", "\"overwrite\":true,\"agent\"");
        check(!authorizeDag("steward", overwrite, null).path("allowed").asBoolean(), "overwrite never covered");
        check(!authorizeDag("steward", MAIL_DAG, null).path("allowed").asBoolean(), "a capability not in the agreement still needs approval");
        JsonNode st = ok(call("status", "{\"subject\":\"steward\"}"));
        check(st.toString().contains("\"standing\"") && st.toString().contains("dolar-natal/*"), "status shows the agreement: " + st);
        // An agreement sent as JSON text (how an LLM tool call delivers objects) is the same.
        fresh();
        grantAgreement(AGREEMENT.replace("\"standing\":[{\"capability\":\"tool.workspace.promote\",\"pins\":{\"agent\":\"steward\",\"target\":\"dolar-natal/*\"}}]",
                "\"standing\":\"[{\\\"capability\\\":\\\"tool.workspace.promote\\\",\\\"pins\\\":{\\\"agent\\\":\\\"steward\\\",\\\"target\\\":\\\"dolar-natal/*\\\"}}]\""));
        check(authorizeDag("steward", promoteDag("dolar-natal/x.md"), null).path("allowed").asBoolean(), "text form works");
        BudgetPlugin.now = java.time.Instant::now;
    }

    static void standingRules() throws Exception {
        fresh();
        BudgetPlugin.today = () -> java.time.LocalDate.of(2026, 12, 3);
        java.util.function.Function<String, String> err = body -> {
            try { JsonNode r = callAs("approval.request", "steward", body, null);
                  return r.path("type").asText().equals("capability.error") ? r.path("payload").asText() : null; }
            catch (Exception e) { throw new RuntimeException(e); }
        };
        check(err.apply(AGREEMENT.replace("\"until\":\"2026-12-24\",", "")) != null, "until required");
        check(err.apply(AGREEMENT.replace("2026-12-24\",\n", "2026-11-01\",\n")) != null, "until in the past refused");
        check(err.apply(AGREEMENT.replace("\"until\":\"2026-12-24\"", "\"until\":\"2028-01-01\"")) != null, "beyond maxStandingDays refused");
        check(err.apply(AGREEMENT.replace(",\"pins\":{\"agent\":\"steward\",\"target\":\"dolar-natal/*\"}", "")) != null, "pins required");
        check(err.apply(AGREEMENT.replace("tool.workspace.promote", "agent.create")) != null, "creation never by agreement");
        check(err.apply(AGREEMENT.replace("tool.workspace.promote", "tool.plugin.apply")) != null, "applying a change never by agreement");
        check(err.apply(AGREEMENT.replace("tool.workspace.promote", "tool.plugin.rollback")) != null, "rolling a change back never by agreement");
        String id1 = ok(callAs("approval.request", "steward", AGREEMENT, null)).path("approvalId").asText();
        String id2 = ok(callAs("approval.request", "steward", AGREEMENT, null)).path("approvalId").asText();
        check(id1.equals(id2), "the same agreement asked twice is one request");
        JsonNode r = authorizeDag("steward", promoteDag("dolar-natal/x.md"), id1);
        check(!r.path("allowed").asBoolean(), "an agreement id is not a DAG approval: " + r);
    }

    static void standingEnds() throws Exception {
        fresh();
        var t0 = java.time.Instant.parse("2026-12-03T10:00:00Z");
        BudgetPlugin.now = () -> t0;
        String id = grantAgreement(AGREEMENT);
        BudgetPlugin.now = () -> java.time.Instant.parse("2026-12-24T12:00:00Z");
        check(authorizeDag("steward", promoteDag("dolar-natal/x.md"), null).path("allowed").asBoolean(), "valid on its last day");
        BudgetPlugin.now = () -> java.time.Instant.parse("2026-12-26T12:00:00Z");
        check(!authorizeDag("steward", promoteDag("dolar-natal/y.md"), null).path("allowed").asBoolean(), "expired after until");
        BudgetPlugin.now = () -> t0;
        fresh();
        BudgetPlugin.now = () -> t0;
        id = grantAgreement(AGREEMENT);
        check(callAs("approval.revoke", "steward", "{\"approvalId\":\"" + id + "\"}", null).path("type").asText()
                .equals("capability.error"), "the agent cannot revoke (only grantors)");
        var bus = new ByteArrayOutputStream();
        JsonNode v = ok(callAs("approval.revoke", "assistant", "{\"approvalId\":\"" + id + "\"}", bus));
        check(v.path("status").asText().equals("revoked") && published(bus, "approval.decided").contains("revoked"), "revoked and told: " + v);
        check(!authorizeDag("steward", promoteDag("dolar-natal/x.md"), null).path("allowed").asBoolean(), "revoked: refused at once");
        BudgetPlugin.now = java.time.Instant::now;
        BudgetPlugin.today = java.time.LocalDate::now;
    }

    static JsonNode inform(String caller, String text, ByteArrayOutputStream bus) throws Exception {
        if (bus == null) bus = new ByteArrayOutputStream();
        BudgetPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.owner.inform",
                KernelEvent.MAPPER.writeValueAsString(Map.of("name", "owner.inform", "input", Map.of("text", text))),
                caller, "c1", "s1")), bus);
        var in = new ByteArrayInputStream(bus.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().startsWith("capability.")) return e;
        }
        throw new AssertionError("no reply published");
    }

    // ── Driving the plugin ────────────────────────────────────────────────────

    static void fresh() throws Exception {
        BudgetPlugin.stateFile = Files.createTempDirectory("mk8budget").resolve("budget.json");
        BudgetPlugin.approvalsFile = BudgetPlugin.stateFile.resolveSibling("approvals.json");
        BudgetPlugin.catalogSchemas = java.util.Map::of;                 // no kernel in these tests
    }

    static JsonNode authorize(String subject, String spend, String caps) throws Exception {
        return ok(call("authorize", "{\"subject\":\"" + subject + "\",\"spend\":" + spend + ",\"capabilities\":" + caps + "}"));
    }

    static JsonNode call(String op, String input) throws Exception { return callAs(op, "engine", input, null); }

    /** Invokes budget.{op} as {@code caller}; {@code bus} (optional) receives everything published. */
    static JsonNode callAs(String op, String caller, String input, ByteArrayOutputStream bus) throws Exception {
        if (bus == null) bus = new ByteArrayOutputStream();
        BudgetPlugin.handle(KernelEvent.MAPPER.writeValueAsString(KernelEvent.withCorrelation("capability.budget." + op,
                "{\"name\":\"budget." + op + "\",\"input\":" + input + "}", caller, "c1", "s1")), bus);
        var in = new ByteArrayInputStream(bus.toByteArray());
        for (String f; (f = KernelEvent.readFrame(in)) != null; ) {
            JsonNode e = KernelEvent.MAPPER.readTree(f);
            if (e.path("type").asText().startsWith("capability.")) return e;
        }
        throw new AssertionError("no reply published");
    }

    static JsonNode ok(JsonNode reply) throws Exception {
        check(reply.path("type").asText().equals("capability.result"), "expected a result, got " + reply);
        return KernelEvent.MAPPER.readTree(reply.path("payload").asText()).path("result");
    }

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + " → " + t); }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }
}
