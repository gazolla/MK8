///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES ../kernel/Kernel.java
//SOURCES ../kernel/interceptors/access/AccessInterceptor.java

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * KernelTests — dependency-free regression tests for the MK8 kernel layer.
 *
 * Run from anywhere:   jbang tests/KernelTests.java
 * Exit code 0 = all passed, 1 = at least one failure.
 *
 * Two kinds of tests:
 *   - unit:        interceptors driven directly through a recording FakeBus (no sockets);
 *   - integration: a real Kernel bound to a throw-away socket, plugins as raw UDS clients.
 */
public class KernelTests {

    static int passed = 0, failed = 0;

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--print-socket")) {   // child-process probe for the socket test
            System.out.println(KernelSocket.PATH);
            return;
        }
        Kernel.LOG_LEVEL = Kernel.LogLevel.WARN;

        test("frame: rejects corrupt length header",               KernelTests::frameRejectsBadLength);
        test("idempotency: result cached, duplicate collapsed",     KernelTests::idempotencyCachesAndCollapses);
        test("idempotency: errors delivered but not cached",        KernelTests::idempotencyDoesNotCacheErrors);
        test("idempotency: in-flight expires with error",           KernelTests::idempotencyInFlightExpires);
        test("idempotency: equal requests collapse across corrIds", KernelTests::semanticCollapseAcrossCallers);
        test("access: a stamped call reaches its provider once, its answer the caller", KernelTests::accessStampEndToEnd);
        test("idempotency: non-idempotent capability not collapsed", KernelTests::nonIdempotentNotCollapsed);
        test("idempotency: key ignores input key order",            KernelTests::requestKeyIsCanonical);
        test("idempotency: per-capability TTL respected",           KernelTests::perCapabilityTtl);
        test("capability: on-demand invoke times out with error",   KernelTests::onDemandTimesOut);
        test("capability: provider death fails queued invokes",     KernelTests::providerDeathFailsPending);
        test("capability: registering again replaces, never duplicates", KernelTests::registeringAgainReplaces);
        test("kernel: a provider that drops mid-call answers the caller, outcome unknown", KernelTests::dropMidCallAnswersCaller);
        test("kernel: a malformed invoke is answered with an error", KernelTests::malformedInvokeAnswered);
        test("lifecycle: an old process' exit leaves the new one alone", KernelTests::oldExitKeepsNewProcess);
        test("lifecycle: a plugin with an open call is not idle",   KernelTests::openCallIsNotIdle);
        test("lifecycle: an open call stops counting at the in-flight limit", KernelTests::openCallExpires);
        test("errors: log.error becomes system.error, once",        KernelTests::logErrorBecomesSystemError);
        test("capability: catalog refresh drops removed plugins",   KernelTests::catalogRefreshSwaps);
        test("catalog: a stopped plugin's capability is listed offline", KernelTests::stoppedPluginStaysListed);
        test("capability: forwarded invoke keeps the caller as source", KernelTests::forwardKeepsCaller);
        test("kernel: reconnect keeps the new connection",          KernelTests::reconnectKeepsNewConnection);
        test("kernel: an observer sees all but log.*, once each",   KernelTests::observerSeesTraffic);
        test("kernel: on-demand spawn failure answers the caller",  KernelTests::spawnFailureAnswersCaller);
        test("kernel: concurrent invokes start one on-demand process", KernelTests::concurrentInvokesSpawnOnce);
        test("catalog: capability.list carries the public contract", KernelTests::capabilityListCarriesContract);
        test("catalog: a runtime registration describes itself",    KernelTests::runtimeRegistrationContract);
        test("kernel: a scan that ends before the kernel starts is not lost", KernelTests::earlyScan);
        test("kernel: scanned plugin.json contract reaches callers", KernelTests::scannedContractReachesCallers);
        test("kernel: idempotent capability runs once for two callers", KernelTests::idempotentRunsOnceOverKernel);
        test("kernel: system.plugin.stop stops a boot-launched plugin", KernelTests::stopRequestStopsPlugin);
        test("kernel: big frames keep flowing while clients also send", KernelTests::deliveryNeverStalls);
        test("socket: a second kernel refuses a live socket",       KernelTests::refusesLiveSocket);
        test("socket: a stale socket file is replaced",             KernelTests::replacesStaleSocket);
        test("socket: -Dmk8.socket, then MK8_SOCKET, then default", KernelTests::socketPathResolution);
        test("process tree: stopping a shim stops its child JVM",   KernelTests::processTreeStopsChildren);
        test("scan: skips '.'/'_' dirs and --scan-exclude names",   KernelTests::scanSkipsExcludedDirs);
        test("jbang: launches paced across processes (stamp file)", KernelTests::jbangPacesAcrossProcesses);
        test("cleanup: interceptor contracts, cached subscribes & lifecycle", KernelTests::cleanupContracts);
        test("schedulers: kernel uses scheduleWithFixedDelay, never scheduleAtFixedRate", KernelTests::schedulersUseFixedDelay);

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ── Unit tests ────────────────────────────────────────────────────────────

    /** Kernel maintenance timers use scheduleWithFixedDelay so OS sleep never causes catch-up bursts. */
    static void schedulersUseFixedDelay() throws Exception {
        Path kernelDir = Files.isDirectory(Path.of("kernel")) ? Path.of("kernel") : Path.of("../kernel");
        List<String> offenders = new ArrayList<>();
        try (var s = Files.walk(kernelDir)) {
            for (Path f : s.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                if (Files.readString(f).contains("scheduleAtFixedRate(")) offenders.add(kernelDir.relativize(f).toString());
            }
        }
        check(offenders.isEmpty(), "use scheduleWithFixedDelay instead of scheduleAtFixedRate in: " + offenders);
    }

    /** A jbang start recorded by another process (the stamp) delays this one; a future stamp does not. */
    static void jbangPacesAcrossProcesses() throws Exception {
        Path dir = Files.createTempDirectory("mk8-jbang-pace");
        Path stamp = dir.resolve(Jbang.STAMP);
        Files.write(stamp, java.nio.ByteBuffer.allocate(Long.BYTES).putLong(System.currentTimeMillis()).array());
        long t0 = System.currentTimeMillis();
        Jbang.pace(dir);
        long waited = System.currentTimeMillis() - t0;
        check(waited >= Jbang.LAUNCH_GAP_MS - 50, "waited for the other process's launch gap (" + waited + " ms)");
        long recorded = java.nio.ByteBuffer.wrap(Files.readAllBytes(stamp)).getLong();
        check(recorded >= t0, "this launch recorded in the stamp");
        check(Jbang.LAUNCH_GAP_MS > 1000, "gap above one second (cmd seeds %RANDOM% in seconds)");

        Files.write(stamp, java.nio.ByteBuffer.allocate(Long.BYTES).putLong(System.currentTimeMillis() + 3_600_000).array());
        t0 = System.currentTimeMillis();
        Jbang.pace(dir);
        check(System.currentTimeMillis() - t0 < 500, "a stamp in the future (clock change) is ignored");
    }

    static void frameRejectsBadLength() throws Exception {
        byte[] huge = {(byte) 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF};
        expectThrows(IOException.class, () -> KernelEvent.readFrame(new ByteArrayInputStream(huge)));
        byte[] negative = {(byte) 0xFF, 0, 0, 0};
        expectThrows(IOException.class, () -> KernelEvent.readFrame(new ByteArrayInputStream(negative)));
    }

    static void idempotencyCachesAndCollapses() throws Exception {
        var bus = new FakeBus();
        var ix  = new IdempotencyInterceptor(bus, 60_000, 60_000);

        check(!ix.intercept(invoke("c1", "a"), null), "first invoke must pass through");
        check(ix.intercept(invoke("c1", "b"), null),  "concurrent duplicate must be collapsed");

        var result = event("capability.result", "c1", "provider");
        check(ix.intercept(result, json(result)), "result must be consumed");
        check(bus.sentTo("a") == 1 && bus.sentTo("b") == 1, "both callers answered once");

        check(ix.intercept(invoke("c1", "c"), null), "later invoke must hit the cache");
        check(bus.sentTo("c") == 1, "cache hit answered");
    }

    static void idempotencyDoesNotCacheErrors() throws Exception {
        var bus = new FakeBus();
        var ix  = new IdempotencyInterceptor(bus, 60_000, 60_000);

        ix.intercept(invoke("c2", "a"), null);
        var error = event("capability.error", "c2", "kernel");
        check(ix.intercept(error, json(error)), "error must be consumed");
        check(bus.sentTo("a") == 1, "caller received the error");
        check(!ix.intercept(invoke("c2", "a"), null), "retry after an error must be forwarded again");
    }

    static void idempotencyInFlightExpires() throws Exception {
        var bus = new FakeBus();
        var ix  = new IdempotencyInterceptor(bus, 60_000, 100);

        ix.intercept(invoke("c3", "a"), null);
        ix.intercept(invoke("c3", "b"), null);
        Thread.sleep(400);

        check(bus.sentTo("a") == 1 && bus.sentTo("b") == 1, "every waiting caller gets an error");
        check(bus.lastSentType("a").equals("capability.error"), "timeout delivered as capability.error");
        check(!ix.intercept(invoke("c3", "a"), null), "corrId released after expiry");
    }

    static void semanticCollapseAcrossCallers() throws Exception {
        var bus = new FakeBus();
        var ix  = new IdempotencyInterceptor(bus, 60_000, 60_000);
        catalog(ix, idempotentEntry("tool.wiki", 600));

        check(!ix.intercept(invokeWith("cA", "a", "tool.wiki", "{\"q\":\"java\",\"lang\":\"pt\"}"), null), "first forwarded");
        check(ix.intercept(invokeWith("cB", "b", "tool.wiki", "{\"lang\":\"pt\",\"q\":\"java\"}"), null),
                "equal request from another caller collapsed");

        var result = event("capability.result", "cA", "provider");
        check(ix.intercept(result, json(result)), "result consumed");
        check(bus.lastSentCorrId("a").equals("cA") && bus.lastSentCorrId("b").equals("cB"),
                "each caller answered with its own correlationId");

        check(ix.intercept(invokeWith("cC", "c", "tool.wiki", "{\"q\":\"java\",\"lang\":\"pt\"}"), null), "cache hit");
        check(bus.lastSentCorrId("c").equals("cC"), "cache hit re-stamped with the caller's correlationId");
        check(!ix.intercept(invokeWith("cD", "d", "tool.wiki", "{\"q\":\"kotlin\"}"), null), "different input forwarded");
    }

    static void nonIdempotentNotCollapsed() throws Exception {
        var bus = new FakeBus();
        var ix  = new IdempotencyInterceptor(bus, 60_000, 60_000);
        catalog(ix, idempotentEntry("tool.wiki", 600));

        check(!ix.intercept(invokeWith("cE", "a", "tool.mail", "{\"to\":\"x\"}"), null), "first forwarded");
        check(!ix.intercept(invokeWith("cF", "b", "tool.mail", "{\"to\":\"x\"}"), null), "second forwarded too");
    }

    static void requestKeyIsCanonical() throws Exception {
        var m = KernelEvent.MAPPER;
        String k1 = IdempotencyInterceptor.requestKey("t", m.readTree("{\"a\":1,\"b\":{\"y\":2,\"x\":[1,2]}}"));
        String k2 = IdempotencyInterceptor.requestKey("t", m.readTree("{\"b\":{\"x\":[1,2],\"y\":2},\"a\":1}"));
        check(k1.equals(k2), "same key regardless of key order");
        check(!k1.equals(IdempotencyInterceptor.requestKey("u", m.readTree("{\"a\":1,\"b\":{\"y\":2,\"x\":[1,2]}}"))),
                "capability name is part of the key");
        check(!k1.equals(IdempotencyInterceptor.requestKey("t", m.readTree("{\"a\":1,\"b\":{\"y\":2,\"x\":[2,1]}}"))),
                "array order matters");
    }

    static void perCapabilityTtl() throws Exception {
        var bus = new FakeBus();
        var ix  = new IdempotencyInterceptor(bus, 60_000, 60_000);
        catalog(ix, idempotentEntry("tool.fast", 1));

        ix.intercept(invokeWith("cG", "a", "tool.fast", "{}"), null);
        var result = event("capability.result", "cG", "provider");
        ix.intercept(result, json(result));
        check(ix.intercept(invokeWith("cH", "b", "tool.fast", "{}"), null), "cached within the TTL");
        Thread.sleep(1_400);
        check(!ix.intercept(invokeWith("cI", "c", "tool.fast", "{}"), null), "forwarded again after the TTL");
    }

    static void forwardKeepsCaller() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000);
        catalog(ix);
        ix.intercept(KernelEvent.of("capability.register",
                "{\"name\":\"tool.x\",\"pluginId\":\"px\",\"triggerEvent\":\"capability.tool.x\"}", "px"), null);
        ix.intercept(invokeCap("c11", "assistant", "tool.x"), null);
        Thread.sleep(700); // a live provider may go through a (single-bidder) auction
        var forwarded = bus.routed.stream().filter(e -> e.type().equals("capability.tool.x")).findFirst();
        check(forwarded.isPresent(), "invoke forwarded to the provider's trigger event");
        check("assistant".equals(forwarded.get().source()), "source is the caller, got " + forwarded.get().source());
        check("c11".equals(forwarded.get().correlationId()), "correlation kept");
    }

    static void onDemandTimesOut() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 100);
        catalog(ix, entry("slow-tool", "tool.slow", true));

        ix.intercept(invokeCap("c4", "caller", "tool.slow"), null);
        check(bus.routed("system.plugin.spawn") == 1, "spawn requested");
        Thread.sleep(400);
        check(bus.routedError("c4").contains("timeout"), "caller gets a timeout error");
        check(bus.routed("system.error") == 1, "an on-demand plugin that never comes up is reported (system.error)");
    }

    static void logErrorBecomesSystemError() throws Exception {
        var bus = new FakeBus();
        Path dir = Files.createTempDirectory("mk8log");
        var ix = new LogInterceptor(bus, new KernelConfig(dir, dir));
        String err = "{\"level\":\"ERROR\",\"source\":\"TELEGRAM\",\"message\":\"[TELEGRAM] ERROR: token refused " + System.nanoTime() + "\"}";   // as Log ships a line
        ix.intercept(KernelEvent.of("log.error", err, "telegram"), null);
        ix.intercept(KernelEvent.of("log.error", err, "telegram"), null);                    // the same again: deduped
        ix.intercept(KernelEvent.of("log.warn", err.replace("ERROR", "WARN"), "telegram"), null);  // handled: not reported
        check(bus.routed("system.error") == 1, "one system.error: " + bus.routed("system.error"));
        var p = KernelEvent.MAPPER.readTree(bus.routed.stream().filter(e -> e.type().equals("system.error")).findFirst().orElseThrow().payload());
        check(p.path("source").asText().equals("TELEGRAM") && p.path("message").asText().startsWith("token refused"), "the line's own prefix is dropped: " + p);
    }

    // ── Plugin life: registration, crash, idle (docs/plano-fortalecimento.md, step 2) ────

    static final List<String> CHAIN = List.of("SecurityInterceptor", "AccessInterceptor", "IdempotencyInterceptor",
            "CapabilityInterceptor", "PluginInterceptor");

    static void registerWiki(Client c) throws Exception {
        c.send(KernelEvent.of("capability.register",
                "{\"name\":\"tool.wiki.lookup\",\"pluginId\":\"wiki\",\"triggerEvent\":\"capability.tool.wiki.lookup\"}", "wiki"));
        Thread.sleep(150);
    }

    static KernelEvent askWiki(String corrId, String caller) {
        return KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"tool.wiki.lookup\",\"input\":{\"q\":\"java\"}}", caller, corrId, null);
    }

    static void registeringAgainReplaces() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000);
        catalog(ix);
        for (String plugin : List.of("px", "px", "py"))
            ix.intercept(KernelEvent.of("capability.register",
                    "{\"name\":\"tool.x\",\"pluginId\":\"" + plugin + "\",\"triggerEvent\":\"capability.tool.x\"}", plugin), null);
        ix.intercept(KernelEvent.withCorrelation("capability.query", "tool.x", "caller", "q", null), null);
        String providers = KernelEvent.MAPPER.readTree(bus.routedPayload("capability.query.result", "q")).path("providers").toString();
        check(providers.equals("[\"px\",\"py\"]"), "px once, and py still beside it: " + providers);
    }

    static void dropMidCallAnswersCaller() throws Exception {
        Path scan = Files.createTempDirectory("mk8scan");
        Files.writeString(Files.createDirectories(scan.resolve("wiki")).resolve("plugin.json"), """
                {"id":"wiki","type":"tool","capabilities":[{"name":"tool.wiki.lookup",
                 "triggerEvent":"capability.tool.wiki.lookup","idempotent":true,"idempotentTtlSeconds":60}]}
                """);
        try (var k = TestKernel.start(CHAIN, scan)) {
            var a = k.connect("assistant");
            var b = k.connect("writer");
            var p = k.connect("wiki", "capability.tool.wiki.lookup");
            registerWiki(p);
            a.send(askWiki("c1", "assistant"));
            check(p.await("capability.tool.wiki.lookup", 3_000) != null, "delivered");
            b.send(KernelEvent.of("system.plugin.disconnected", "{\"id\":\"wiki\"}", "writer"));
            check(a.await("capability.error", 400) == null, "another plugin cannot announce the drop");
            p.close();
            KernelEvent e = a.await("capability.error", 3_000);
            check(e != null && "c1".equals(e.correlationId()), "the caller is told at once");
            JsonNode why = KernelEvent.MAPPER.readTree(e.payload());
            check(why.path("outcome").asText().equals("unknown") && why.path("reason").asText().contains("wiki"),
                    "the work may have been done, and the error says so: " + why);

            var p2 = k.connect("wiki", "capability.tool.wiki.lookup");
            registerWiki(p2);
            b.send(askWiki("c2", "writer"));
            KernelEvent work = p2.await("capability.tool.wiki.lookup", 3_000);
            check(work != null, "an equal call reaches the new process instead of joining the lost one");
            p2.send(KernelEvent.withCorrelation("capability.result", "{\"result\":\"ok\"}", "wiki", work.correlationId(), null));
            p2.close();                                         // answers and leaves: not a lost call
            check(b.await("capability.result", 3_000) != null, "answered");
            check(b.await("capability.error", 500) == null, "no error after the answer");
        }
    }

    static void malformedInvokeAnswered() throws Exception {
        try (var k = TestKernel.start(CHAIN)) {
            var c = k.connect("assistant");
            for (String bad : List.of("not json", "[1]", "{}")) {
                c.send(KernelEvent.withCorrelation("capability.invoke", bad, "assistant", "bad-" + bad.length(), null));
                KernelEvent e = c.await("capability.error", 2_000);
                check(e != null && ("bad-" + bad.length()).equals(e.correlationId()), "answered: " + bad);
            }
        }
    }

    /** scan root with one on-demand agent whose process only sleeps; the tests connect in its place. */
    static Path sleeperScan(int idleSeconds) throws Exception {
        Path scan = Files.createTempDirectory("mk8scan"), dir = Files.createDirectories(scan.resolve("slow"));
        Files.writeString(dir.resolve("Sleeper.java"),
                "class Sleeper { public static void main(String[] a) throws Exception { Thread.sleep(60_000); } }");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString().replace('\\', '/');
        Files.writeString(dir.resolve("plugin.json"), """
                {"id":"slow","type":"agent","lifecycle":{"mode":"on-demand","idleTimeoutSeconds":%d},
                 "launch":{"command":["%s","Sleeper.java"]},"capabilities":[{"name":"agent.slow"}]}
                """.formatted(idleSeconds, java));
        return scan;
    }

    @SuppressWarnings("unchecked")
    static Map<String, PluginInterceptor.ManagedProcess> managed(PluginInterceptor ix) throws Exception {
        var f = PluginInterceptor.class.getDeclaredField("managed");
        f.setAccessible(true);
        return (Map<String, PluginInterceptor.ManagedProcess>) f.get(ix);
    }

    static void oldExitKeepsNewProcess() throws Exception {
        Path scan = sleeperScan(600);
        var bus = new FakeBus();
        var ix  = new PluginInterceptor(bus, new KernelConfig(scan, scan.resolve("logs")));
        ix.scan();
        var spawn = KernelEvent.of("system.plugin.spawn", "{\"capabilityName\":\"agent.slow\"}", "kernel");
        Process first = null, second = null;
        try {
            ix.intercept(spawn, null);
            first = managed(ix).remove("slow").process();       // what a stop does before the old process is gone
            ix.intercept(spawn, null);
            second = managed(ix).get("slow").process();
            first.destroyForcibly().waitFor();
            Thread.sleep(300);
            check(managed(ix).containsKey("slow"), "the new process is still managed");
            check(bus.routed("system.plugin.died") == 0, "and not reported dead");
            second.destroyForcibly().waitFor();
            Thread.sleep(300);
            check(!managed(ix).containsKey("slow") && bus.routed("system.plugin.died") == 1, "its own exit is reported");
        } finally {
            if (first  != null) first.destroyForcibly();
            if (second != null) second.destroyForcibly();
        }
    }

    static void openCallIsNotIdle() throws Exception {
        try (var k = TestKernel.start(CHAIN, sleeperScan(1))) {
            var ix = (PluginInterceptor) k.kernel.interceptors.stream()
                    .filter(i -> i instanceof PluginInterceptor).findFirst().orElseThrow();
            var caller = k.connect("assistant");
            try {
                caller.send(invokeCap("long", "assistant", "agent.slow"));
                Thread.sleep(500);
                check(managed(ix).containsKey("slow"), "started on demand");
                var slow = k.connect("slow");
                slow.send(KernelEvent.of("capability.register", "{\"name\":\"agent.slow\",\"pluginId\":\"slow\"}", "slow"));
                KernelEvent work = slow.await("message.slow", 3_000);
                check(work != null, "the call was delivered");
                Thread.sleep(1_300);                            // longer than the idle limit, still working
                ix.checkIdlePlugins();
                check(managed(ix).containsKey("slow"), "kept while the call is open");
                slow.send(KernelEvent.withCorrelation("capability.result", "{\"result\":\"ok\"}", "slow", work.correlationId(), null));
                check(caller.await("capability.result", 3_000) != null, "the long answer arrives");
                Thread.sleep(1_300);
                ix.checkIdlePlugins();
                check(!managed(ix).containsKey("slow"), "stopped once really idle");
            } finally {
                managed(ix).values().forEach(m -> m.process().destroyForcibly());
            }
        }
    }

    static void openCallExpires() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000, 300);
        catalog(ix);
        ix.intercept(KernelEvent.of("capability.register", "{\"name\":\"tool.x\",\"pluginId\":\"px\"}", "px"), null);
        ix.intercept(invokeCap("c", "caller", "tool.x"), null);
        var idle = KernelEvent.of("system.plugin.idle", "{\"pluginId\":\"px\"}", "plugin-lifecycle");
        long before = bus.routed("system.plugin.usage");
        ix.intercept(idle, null);
        check(bus.routed("system.plugin.usage") == before + 1, "in use while the call is open");
        Thread.sleep(400);
        ix.intercept(idle, null);
        check(bus.routed("system.plugin.usage") == before + 1, "a call never answered does not hold the plugin forever");
    }

    static void providerDeathFailsPending() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000);
        catalog(ix, entry("dying-tool", "tool.dying", true));

        ix.intercept(invokeCap("c5", "caller", "tool.dying"), null);
        ix.intercept(KernelEvent.of("system.plugin.died",
                "{\"pluginId\":\"dying-tool\",\"reason\":\"spawn failed\"}", "plugin-lifecycle"), null);
        check(bus.routedError("c5").contains("dying-tool"), "queued invoke failed immediately");
    }

    static void catalogRefreshSwaps() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000);
        catalog(ix, entry("old", "tool.old", true));
        catalog(ix, entry("new", "tool.new", true));   // second scan: "old" was removed

        ix.intercept(invokeCap("c6", "caller", "system.capability.list"), null);
        String list = bus.routedPayload("capability.result", "c6");
        check(list.contains("tool.new"),  "new capability listed");
        check(!list.contains("tool.old"), "removed capability no longer listed");
    }

    static void stoppedPluginStaysListed() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000);
        catalog(ix, entry("tool-search", "tool.search.query", true));
        ix.intercept(KernelEvent.of("capability.register",
                "{\"name\":\"tool.search.query\",\"pluginId\":\"tool-search\"}", "tool-search"), null);
        ix.intercept(KernelEvent.of("system.plugin.died",
                "{\"pluginId\":\"tool-search\",\"reason\":\"idle-timeout\"}", "plugin-lifecycle"), null);   // idle stop

        ix.intercept(invokeCap("c13", "caller", "system.capability.list"), null);
        JsonNode list = KernelEvent.MAPPER.readTree(
                KernelEvent.MAPPER.readTree(bus.routedPayload("capability.result", "c13")).path("result").asText());
        JsonNode item = null;
        for (JsonNode i : list) if (i.path("capability").asText().equals("tool.search.query")) item = i;
        check(item != null, "an idle-stopped capability is still listed: " + list);
        check(!item.path("live").asBoolean(true) && item.path("onDemand").asBoolean(false), "listed as offline, on-demand: " + item);
    }

    static void capabilityListCarriesContract() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000);
        catalog(ix, """
                {"pluginId":"wiki","capabilityName":"tool.wiki","pluginType":"tool",
                 "description":"Looks things up","tags":["research"],
                 "inputSchema":{"type":"object","properties":{"q":{"type":"string"}}}}
                """);
        ix.intercept(invokeCap("c8", "caller", "system.capability.list"), null);
        JsonNode item = KernelEvent.MAPPER.readTree(
                KernelEvent.MAPPER.readTree(bus.routedPayload("capability.result", "c8")).path("result").asText()).get(0);
        check(item.path("type").asText().equals("tool"),              "provider type listed");
        check(item.path("description").asText().equals("Looks things up"), "description listed");
        check(item.path("inputSchema").path("properties").has("q"),   "inputSchema listed");
        check(item.path("tags").get(0).asText().equals("research"),    "tags listed");
    }

    static void runtimeRegistrationContract() throws Exception {
        var bus = new FakeBus();
        var ix  = new CapabilityInterceptor(bus, 60_000);
        catalog(ix, """
                {"pluginId":"wiki","capabilityName":"tool.wiki","pluginType":"tool","description":"Declared"}
                """);
        ix.intercept(KernelEvent.of("capability.register", """
                {"name":"mcp.files.read","pluginId":"mcp","type":"tool","description":"Reads a file",
                 "tags":["mcp"],"inputSchema":{"type":"object","properties":{"path":{"type":"string"}}}}
                """, "mcp"), null);
        ix.intercept(KernelEvent.of("capability.register",
                "{\"name\":\"tool.wiki\",\"pluginId\":\"wiki\",\"type\":\"agent\",\"description\":\"Overridden?\"}", "wiki"), null);
        ix.intercept(invokeCap("c12", "caller", "system.capability.list"), null);
        JsonNode list = KernelEvent.MAPPER.readTree(
                KernelEvent.MAPPER.readTree(bus.routedPayload("capability.result", "c12")).path("result").asText());
        JsonNode mcp = null, wiki = null;
        for (JsonNode i : list) {
            if (i.path("capability").asText().equals("mcp.files.read")) mcp = i;
            if (i.path("capability").asText().equals("tool.wiki")) wiki = i;
        }
        check(mcp != null && mcp.path("type").asText().equals("tool") && mcp.path("description").asText().equals("Reads a file")
                && mcp.path("inputSchema").path("properties").has("path") && mcp.path("tags").get(0).asText().equals("mcp"),
                "undeclared capability listed with its own contract: " + mcp);
        check(wiki != null && wiki.path("description").asText().equals("Declared") && wiki.path("type").asText().equals("tool"),
                "a declared contract is never overridden by a registration: " + wiki);
    }

    // ── Integration tests (real Kernel over UDS) ──────────────────────────────

    static void scannedContractReachesCallers() throws Exception {
        Path scan = Files.createTempDirectory("mk8scan");
        Path dir  = Files.createDirectories(scan.resolve("wiki"));
        Files.writeString(dir.resolve("plugin.json"), """
                {"id":"wiki","type":"tool","lifecycle":{"mode":"on-demand"},
                 "launch":{"command":["jbang","Wiki.java"]},
                 "capabilities":[{"name":"tool.wiki.lookup","triggerEvent":"capability.tool.wiki.lookup",
                   "description":"Wikipedia lookup","internal":true,"idempotent":true,
                   "inputSchema":{"type":"object","required":["query"]}}]}
                """);
        try (var k = TestKernel.start(List.of("IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor"), scan)) {
            var caller = k.connect("caller");
            caller.send(KernelEvent.withCorrelation("capability.invoke",
                    "{\"name\":\"system.capability.list\"}", "caller", "c9", null));
            KernelEvent reply = caller.await("capability.result", 5_000);
            check(reply != null, "capability list answered");
            String list = KernelEvent.MAPPER.readTree(reply.payload()).path("result").asText();
            check(list.contains("Wikipedia lookup"), "description from plugin.json is in the catalog");
            check(list.contains("\"required\":[\"query\"]"), "inputSchema from plugin.json is in the catalog");
            check(list.contains("\"internal\":true"), "internal flag is in the catalog");
            check(list.contains("\"idempotent\":true"), "idempotent flag is in the catalog");
        }
    }

    static void idempotentRunsOnceOverKernel() throws Exception {
        Path scan = Files.createTempDirectory("mk8scan");
        Path dir  = Files.createDirectories(scan.resolve("wiki"));
        Files.writeString(dir.resolve("plugin.json"), """
                {"id":"wiki","type":"tool",
                 "capabilities":[{"name":"tool.wiki.lookup","triggerEvent":"capability.tool.wiki.lookup",
                   "idempotent":true,"idempotentTtlSeconds":60}]}
                """);
        try (var k = TestKernel.start(List.of("IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor"), scan)) {
            var provider = k.connect("wiki", "capability.tool.wiki.lookup");
            provider.send(KernelEvent.of("capability.register",
                    "{\"name\":\"tool.wiki.lookup\",\"pluginId\":\"wiki\",\"triggerEvent\":\"capability.tool.wiki.lookup\"}", "wiki"));
            var a = k.connect("caller-a");
            var b = k.connect("caller-b");
            Thread.sleep(200);

            String payload = "{\"name\":\"tool.wiki.lookup\",\"input\":{\"query\":\"java\"}}";
            a.send(KernelEvent.withCorrelation("capability.invoke", payload, "caller-a", "corr-a", null));
            KernelEvent work = provider.await("capability.tool.wiki.lookup", 3_000);
            check(work != null, "provider received the invoke");
            b.send(KernelEvent.withCorrelation("capability.invoke", payload, "caller-b", "corr-b", null));
            Thread.sleep(200);
            provider.send(KernelEvent.withCorrelation("capability.result", "{\"result\":\"ok\"}", "wiki",
                    work.correlationId(), null));

            KernelEvent ra = a.await("capability.result", 3_000), rb = b.await("capability.result", 3_000);
            check(ra != null && "corr-a".equals(ra.correlationId()), "caller A answered with its correlationId");
            check(rb != null && "corr-b".equals(rb.correlationId()), "caller B answered with its correlationId");
            check(provider.await("capability.tool.wiki.lookup", 500) == null, "provider executed only once");
        }
    }

    static void stopRequestStopsPlugin() throws Exception {
        // A process the kernel did not spawn (as if a boot script launched it).
        Path src = Files.createTempDirectory("mk8proc").resolve("Sleeper.java");
        Files.writeString(src, "class Sleeper { public static void main(String[] a) throws Exception { Thread.sleep(120_000); } }");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process sleeper = new ProcessBuilder(java, src.toString()).start();
        try (var k = TestKernel.start(List.of("PluginInterceptor"))) {
            var observer = k.connect("observer", "system.plugin.stopped");
            var worker   = k.connect("worker");
            worker.send(KernelEvent.of("plugin.ready",
                    "{\"id\":\"worker\",\"pid\":" + sleeper.pid() + "}", "worker"));
            Thread.sleep(200);
            observer.send(KernelEvent.of("system.plugin.stop", "{\"pluginId\":\"worker\"}", "observer"));
            check(sleeper.waitFor(10, TimeUnit.SECONDS), "process stopped by the kernel");
            check(observer.await("system.plugin.stopped", 3_000) != null, "system.plugin.stopped announced");
        } finally {
            sleeper.destroyForcibly();
        }
    }

    /**
     * The kernel reads and writes each connection at once. On Windows, a virtual-thread writer
     * that has to wait for room on a Unix socket while a virtual-thread reader waits on the same
     * socket could miss the wake-up and park forever (RoutingEval stalled: an observer stopped
     * receiving, its reply included). 16 clients take big and small frames while each also sends.
     */
    static void deliveryNeverStalls() throws Exception {
        int clients = 16, frames = 150;
        try (var k = TestKernel.start(List.of())) {
            List<Client> workers = new ArrayList<>();
            for (int i = 0; i < clients; i++) workers.add(k.connect("w" + i, "bulk.data"));
            var sender = k.connect("sender");
            var stop = new java.util.concurrent.atomic.AtomicBoolean();
            for (int i = 0; i < clients; i++) {                 // each client also talks to the kernel
                Client w = workers.get(i); String id = "w" + i;
                Thread.ofVirtual().start(() -> {
                    try { while (!stop.get()) { w.send(KernelEvent.of("chatter.x", "{\"t\":\"" + "c".repeat(1500) + "\"}", id)); Thread.sleep(5); } }
                    catch (Exception ignored) {}
                });
            }
            Random r = new Random(7);
            for (int f = 0; f < frames; f++) {
                int len = r.nextInt(10) < 7 ? 500 : 50_000 + r.nextInt(350_000);
                sender.send(KernelEvent.of("bulk.data", "{\"n\":" + f + ",\"t\":\"" + "x".repeat(len) + "\"}", "sender"));
            }
            long deadline = System.currentTimeMillis() + 60_000;
            try {
                for (int i = 0; i < clients; i++) {
                    int got = 0;
                    while (got < frames && System.currentTimeMillis() < deadline) {
                        KernelEvent e = workers.get(i).inbox.poll(500, TimeUnit.MILLISECONDS);
                        if (e != null && e.type().equals("bulk.data")) got++;
                    }
                    check(got == frames, "client w" + i + " received " + got + " of " + frames + " frames (delivery stalled)");
                }
            } finally { stop.set(true); }
        }
    }

    static void reconnectKeepsNewConnection() throws Exception {
        try (var k = TestKernel.start(List.of())) {
            var observer = k.connect("observer", "system.plugin.disconnected");
            var oldConn  = k.connect("worker");
            var newConn  = k.connect("worker");
            var sender   = k.connect("sender");
            oldConn.close();
            Thread.sleep(300);

            sender.send(KernelEvent.of("message.worker", "{\"hello\":1}", "sender"));
            check(newConn.await("message.worker", 2_000) != null, "new connection still receives direct messages");
            check(observer.await("system.plugin.disconnected", 300) == null,
                    "stale drop is not announced as a disconnect (would trigger a restart)");
        }
    }

    static void observerSeesTraffic() throws Exception {
        try (var k = TestKernel.start(List.of("LogInterceptor"))) {
            var dash   = k.connect("dash", true, "chat.prompt");          // also subscribes one type
            var worker = k.connect("worker", "chat.prompt");
            var sender = k.connect("sender");
            sender.send(KernelEvent.of("chat.prompt", "{}", "sender"));
            sender.send(KernelEvent.of("tool.unsubscribed", "{}", "sender"));
            sender.send(KernelEvent.of("message.worker", "{}", "sender"));
            sender.send(KernelEvent.of("log.info", "{\"level\":\"INFO\",\"message\":\"x\"}", "sender"));
            dash.send(KernelEvent.of("own.event", "{}", "dash"));
            check(worker.await("chat.prompt", 2_000) != null, "subscribers still get the event");
            check(worker.await("message.worker", 2_000) != null, "the target still gets its direct message");
            Thread.sleep(500);
            List<String> seen = new ArrayList<>();
            dash.inbox.forEach(e -> seen.add(e.type()));
            check(Collections.frequency(seen, "chat.prompt") == 1, "a subscribed event arrives once: " + seen);
            check(seen.contains("tool.unsubscribed"), "what nobody subscribes arrives: " + seen);
            check(seen.contains("message.worker"), "direct messages arrive: " + seen);
            check(!seen.contains("log.info"), "log.* does not arrive: " + seen);
            check(!seen.contains("own.event"), "its own events do not come back: " + seen);
        }
    }

    static void spawnFailureAnswersCaller() throws Exception {
        Path scan = Files.createTempDirectory("mk8scan");
        Path dir  = Files.createDirectories(scan.resolve("broken-tool"));
        Files.writeString(dir.resolve("plugin.json"), """
                {"id":"broken-tool","type":"tool",
                 "lifecycle":{"mode":"on-demand"},
                 "launch":{"command":["mk8-command-that-does-not-exist"]},
                 "capabilities":[{"name":"tool.broken","triggerEvent":"capability.tool.broken"}]}
                """);
        try (var k = TestKernel.start(List.of("IdempotencyInterceptor", "CapabilityInterceptor", "PluginInterceptor"), scan)) {
            Thread.sleep(500); // let the catalog scan finish
            var caller = k.connect("caller");
            caller.send(KernelEvent.withCorrelation("capability.invoke",
                    "{\"name\":\"tool.broken\"}", "caller", "c7", null));
            KernelEvent reply = caller.await("capability.error", 5_000);
            check(reply != null, "caller receives capability.error instead of hanging");
            check(reply != null && reply.payload().contains("spawn failed"), "error explains the spawn failure");
        }
    }

    /**
     * Premise of the concurrency plan (docs/concorrencia.md, T8): however many callers ask at once,
     * a stopped on-demand plugin gets ONE process — so a lock inside that process is enough.
     * The fixture plugin never registers: it records its pid in a marker file and sleeps.
     */
    /** PluginInterceptor scans in the background from onStart(): on a slow machine it ended before anyone was listening. */
    static void earlyScan() throws Exception {
        Path scan = Files.createTempDirectory("mk8scan");
        for (String id : List.of("early-a", "early-b"))
            Files.writeString(Files.createDirectories(scan.resolve(id)).resolve("plugin.json"),
                    "{\"id\":\"" + id + "\",\"type\":\"tool\",\"lifecycle\":{\"mode\":\"on-demand\"},\"launch\":{\"command\":[\"java\"]},"
                            + "\"capabilities\":[{\"name\":\"tool." + id + "\",\"triggerEvent\":\"capability.tool." + id + "\"}]}");
        Path socket = Files.createTempDirectory("mk8t").resolve("k.sock");
        try (var k = TestKernel.startAt(List.of("CapabilityInterceptor", "PluginInterceptor"), scan, socket, 700)) {
            var c = k.connect("asker");
            c.send(KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"system.capability.list\",\"input\":{}}", "asker", "early-1", null));
            KernelEvent answer = c.await("capability.result", 5_000);
            check(answer != null && answer.payload().contains("tool.early-a") && answer.payload().contains("tool.early-b"),
                    "the catalog scanned before the start is known: " + (answer == null ? "no answer" : answer.payload()));
        }
    }

    static void concurrentInvokesSpawnOnce() throws Exception {
        Path scan   = Files.createTempDirectory("mk8scan");
        Path dir    = Files.createDirectories(scan.resolve("slow-tool"));
        Path marker = dir.resolve("starts.txt");
        Files.writeString(dir.resolve("Marker.java"), """
                import java.nio.file.*;
                class Marker { public static void main(String[] a) throws Exception {
                    Files.writeString(Path.of(a[0]), ProcessHandle.current().pid() + System.lineSeparator(),
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    Thread.sleep(60_000);
                } }""");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString().replace("\\", "/");
        Files.writeString(dir.resolve("plugin.json"), """
                {"id":"slow-tool","type":"tool",
                 "lifecycle":{"mode":"on-demand"},
                 "launch":{"command":["%s","Marker.java","%s"]},
                 "capabilities":[{"name":"tool.slow","triggerEvent":"capability.tool.slow"}]}
                """.formatted(java, marker.toString().replace("\\", "/")));
        try (var k = TestKernel.start(List.of("CapabilityInterceptor", "PluginInterceptor"), scan)) {
            Thread.sleep(500); // let the catalog scan finish
            int callers = 6;
            var ready = new CountDownLatch(1);
            var done  = new CountDownLatch(callers);
            for (int i = 0; i < callers; i++) {
                var c = k.connect("caller" + i);
                int n = i;
                Thread.ofVirtual().start(() -> {
                    try {
                        ready.await();
                        c.send(KernelEvent.withCorrelation("capability.invoke",
                                "{\"name\":\"tool.slow\",\"input\":{\"n\":" + n + "}}", "caller" + n, "slow-" + n, null));
                    } catch (Exception ignored) {
                    } finally { done.countDown(); }
                });
            }
            ready.countDown();
            done.await(5, TimeUnit.SECONDS);
            long deadline = System.currentTimeMillis() + 15_000;   // the first start may compile Marker.java
            while (!Files.exists(marker) && System.currentTimeMillis() < deadline) Thread.sleep(100);
            Thread.sleep(3_000);                                   // room for a wrong second start to show up
            List<String> pids = Files.exists(marker) ? Files.readAllLines(marker).stream().filter(l -> !l.isBlank()).toList() : List.of();
            try {
                check(pids.size() == 1, callers + " concurrent callers started exactly one process (started: " + pids.size() + ")");
            } finally {
                for (String pid : pids) ProcessHandle.of(Long.parseLong(pid.trim())).ifPresent(ProcessHandle::destroyForcibly);
            }
        }
    }

    static void cleanupContracts() throws Exception {
        var bus = new FakeBus();
        var cap = new CapabilityInterceptor(bus, 60_000);
        check(cap.publishes().contains("capability.query.result"), "CapabilityInterceptor publishes query.result");
        check(!cap.publishes().contains("system.catalog.refresh"), "CapabilityInterceptor does not publish unused catalog.refresh");
        check(!cap.subscribes().contains("capability.query.result"), "CapabilityInterceptor does not subscribe to query.result");

        var idem = new IdempotencyInterceptor(bus, 60_000, 60_000);
        check(idem.subscribes() == idem.subscribes(), "IdempotencyInterceptor reuses static subscribed set");
        check(idem.handles("capability.invoke") && !idem.handles("chat.prompt"), "IdempotencyInterceptor handles exact subscribed events");

        var bb = new BlackboardInterceptor(bus);
        check(bb instanceof InterceptorLifecycle, "BlackboardInterceptor starts cleaner via InterceptorLifecycle");
        bb.onStart();
        bb.onStart(); // idempotent start
    }

    static void scanSkipsExcludedDirs() throws Exception {
        Path root = Files.createTempDirectory("mk8scan");
        for (String d : List.of("tools/real", "tools/_staging-real-1", "tools/_backup-real-1", ".git/hooks", "workspace/demo"))
            Files.writeString(Files.createDirectories(root.resolve(d)).resolve("plugin.json"), "{}");
        var ix = new PluginInterceptor(new FakeBus(), new KernelConfig(root, root.resolve("logs"), Set.of("workspace")));
        var found = ix.findPluginFiles().stream().map(p -> root.relativize(p.getParent()).toString().replace('\\', '/')).toList();
        check(found.equals(List.of("tools/real")), "only real plugins scanned: " + found);
    }

    static void refusesLiveSocket() throws Exception {
        try (var k = TestKernel.start(List.of())) {
            var second = new Kernel();
            second.socketPath = k.kernel.socketPath;
            expectThrows(IllegalStateException.class, () -> second.start(List.of()));
            var client = k.connect("still-here");
            client.send(KernelEvent.of("message.still-here", "{}", "still-here"));
            check(client.await("message.still-here", 2_000) != null, "first kernel keeps its socket");
        }
    }

    static void replacesStaleSocket() throws Exception {
        Path socket = Files.createTempDirectory("mk8t").resolve("k.sock");
        Files.writeString(socket, "left over by a crashed kernel");
        check(!KernelSocket.isAlive(socket), "a plain file is not a live kernel");
        try (var k = TestKernel.startAt(List.of(), Files.createTempDirectory("mk8scan"), socket)) {
            check(KernelSocket.isAlive(socket), "kernel took over the stale path");
        }
    }

    static void socketPathResolution() throws Exception {
        check(probeSocket(Map.of(), List.of()).equals(KernelSocket.DEFAULT), "default path");
        check(probeSocket(Map.of("MK8_SOCKET", "/tmp/env.sock"), List.of()).equals("/tmp/env.sock"),
                "MK8_SOCKET is inherited by child processes");
        check(probeSocket(Map.of("MK8_SOCKET", "/tmp/env.sock"), List.of("-Dmk8.socket=/tmp/prop.sock"))
                .equals("/tmp/prop.sock"), "-Dmk8.socket wins over MK8_SOCKET");
    }

    /** Runs this test class in a child JVM and returns the socket path it resolves. */
    static String probeSocket(Map<String, String> env, List<String> jvmArgs) throws Exception {
        var cmd = new ArrayList<String>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.addAll(jvmArgs);
        cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), "KernelTests", "--print-socket"));
        var pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().remove("MK8_SOCKET");
        pb.environment().putAll(env);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes()).strip();
        p.waitFor(30, TimeUnit.SECONDS);
        String[] lines = out.split("\\R");
        return lines[lines.length - 1].replaceFirst("^\\[[^]]*] ", ""); // drop the timestamp prefix
    }

    static void processTreeStopsChildren() throws Exception {
        Path dir = Files.createTempDirectory("mk8proc");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Files.writeString(dir.resolve("Sleeper.java"),
                "class Sleeper { public static void main(String[] a) throws Exception { Thread.sleep(120_000); } }");
        Files.writeString(dir.resolve("Shim.java"), """
                class Shim { public static void main(String[] a) throws Exception {
                    new ProcessBuilder(a[0], a[1]).inheritIO().start(); Thread.sleep(120_000); } }
                """);
        Process shim = new ProcessBuilder(java, dir.resolve("Shim.java").toString(),
                java, dir.resolve("Sleeper.java").toString()).start();
        try {
            long deadline = System.currentTimeMillis() + 20_000;
            while (shim.descendants().findAny().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(100);
            var child = shim.descendants().findAny();
            check(child.isPresent(), "shim started a child JVM");
            ProcessTree.stop(shim, 3_000);
            Thread.sleep(300);
            check(!shim.isAlive(), "shim stopped");
            check(!child.get().isAlive(), "child JVM stopped too (no orphan)");
        } finally {
            shim.descendants().forEach(ProcessHandle::destroyForcibly);
            shim.destroyForcibly();
        }
    }

    // ── Test helpers ──────────────────────────────────────────────────────────

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try {
            body.run();
            passed++;
            System.out.println("  PASS  " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("  FAIL  " + name + " → " + t.getMessage());
        }
    }

    static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }

    static void expectThrows(Class<? extends Throwable> type, Body body) {
        try { body.run(); }
        catch (Throwable t) { if (type.isInstance(t)) return; throw new AssertionError("expected " + type.getSimpleName() + " got " + t); }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    static KernelEvent event(String type, String corrId, String source) {
        return KernelEvent.withCorrelation(type, "{}", source, corrId, null);
    }

    static KernelEvent invoke(String corrId, String source) {
        return KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"x\"}", source, corrId, null);
    }

    static KernelEvent invokeCap(String corrId, String source, String cap) {
        return KernelEvent.withCorrelation("capability.invoke", "{\"name\":\"" + cap + "\"}", source, corrId, null);
    }

    static KernelEvent invokeWith(String corrId, String source, String cap, String input) {
        return KernelEvent.withCorrelation("capability.invoke",
                "{\"name\":\"" + cap + "\",\"input\":" + input + "}", source, corrId, null);
    }

    static String idempotentEntry(String cap, int ttlSeconds) {
        return "{\"pluginId\":\"p\",\"capabilityName\":\"" + cap
             + "\",\"idempotent\":true,\"idempotentTtlSeconds\":" + ttlSeconds + "}";
    }

    static String json(KernelEvent e) throws Exception { return KernelEvent.MAPPER.writeValueAsString(e); }

    static String entry(String pluginId, String cap, boolean onDemand) {
        return "{\"pluginId\":\"" + pluginId + "\",\"capabilityName\":\"" + cap + "\",\"onDemand\":" + onDemand + "}";
    }

    /** Simulates one PluginInterceptor scan: catalog entries followed by catalog.ready. */
    static void catalog(EventInterceptor ix, String... entries) throws Exception {
        for (String e : entries) ix.intercept(KernelEvent.of("system.catalog.entry", e, "plugin-lifecycle"), null);
        ix.intercept(KernelEvent.of("system.catalog.ready", "{}", "plugin-lifecycle"), null);
    }

    /** KernelBus that records everything instead of delivering it. */
    static class FakeBus implements KernelBus {
        final List<String[]>     sent    = new CopyOnWriteArrayList<>(); // {pluginId, json}
        final List<KernelEvent>  routed  = new CopyOnWriteArrayList<>();
        final Map<String,String> pending = new ConcurrentHashMap<>();

        public void   sendTo(String pluginId, String json)      { sent.add(new String[]{pluginId, json}); }
        public void   route(KernelEvent event)                  { routed.add(event); }
        public void   addPendingRoute(String corrId, String id) { pending.put(corrId, id); }
        public String removePendingRoute(String corrId)         { return pending.remove(corrId); }

        long sentTo(String id) { return sent.stream().filter(s -> s[0].equals(id)).count(); }

        String lastSentType(String id) throws Exception { return lastSent(id).path("type").asText(); }

        String lastSentCorrId(String id) throws Exception { return lastSent(id).path("correlationId").asText(); }

        JsonNode lastSent(String id) throws Exception {
            String json = sent.stream().filter(s -> s[0].equals(id)).reduce((a, b) -> b).orElseThrow()[1];
            return KernelEvent.MAPPER.readTree(json);
        }

        long routed(String type) { return routed.stream().filter(e -> e.type().equals(type)).count(); }

        String routedPayload(String type, String corrId) {
            return routed.stream()
                    .filter(e -> e.type().equals(type) && corrId.equals(e.correlationId()))
                    .map(KernelEvent::payload).findFirst().orElse("");
        }

        String routedError(String corrId) { return routedPayload("capability.error", corrId); }
    }

    /** A real Kernel on a private socket, plus raw UDS clients. */
    /** AccessInterceptor in a real kernel: the stamped copy is routed like the original (docs/kiwi/family-f2-plano.md §2). */
    static void accessStampEndToEnd() throws Exception {
        Path scan = Files.createTempDirectory("mk8scan");
        Files.createDirectories(scan.resolve("acme"));
        Files.createDirectories(scan.resolve("wiki"));
        Files.writeString(scan.resolve("acme/plugin.json"), "{\"id\":\"acme\",\"type\":\"system\",\"accessPolicy\":true,\"capabilities\":[]}");
        Files.writeString(scan.resolve("wiki/plugin.json"), """
                {"id":"wiki","type":"tool","capabilities":[{"name":"tool.wiki.lookup","triggerEvent":"capability.tool.wiki.lookup",
                   "idempotent":true,"idempotentTtlSeconds":60}]}
                """);
        try (var k = TestKernel.start(List.of("SecurityInterceptor", "AccessInterceptor", "IdempotencyInterceptor",
                "CapabilityInterceptor", "PluginInterceptor"), scan)) {
            var acme = k.connect("acme");
            var provider = k.connect("wiki", "capability.tool.wiki.lookup");
            provider.send(KernelEvent.of("capability.register",
                    "{\"name\":\"tool.wiki.lookup\",\"pluginId\":\"wiki\",\"triggerEvent\":\"capability.tool.wiki.lookup\"}", "wiki"));
            var caller = k.connect("assistant");
            Thread.sleep(200);
            acme.send(KernelEvent.of("access.policy", "{\"principals\":[{\"id\":\"ana\",\"guarded\":false,\"home\":\"ana\",\"sessions\":[\"tg-77\"]}]}", "acme"));
            Thread.sleep(200);

            caller.send(KernelEvent.withCorrelation("capability.invoke",
                    "{\"name\":\"tool.wiki.lookup\",\"input\":{\"q\":\"java\"},\"principal\":{\"id\":\"dono\"}}", "assistant", "corr-1", "tg-77-9f"));
            KernelEvent work = provider.await("capability.tool.wiki.lookup", 3_000);
            check(work != null, "the provider received the call");
            JsonNode who = KernelEvent.MAPPER.readTree(work.payload()).path("principal");
            check(who.path("id").asText().equals("ana") && who.path("home").asText().equals("ana") && !who.has("sessions"),
                    "stamped with who calls, the forged one gone: " + who);
            check("tg-77-9f".equals(work.sessionId()), "its session kept");
            check(provider.await("capability.tool.wiki.lookup", 400) == null, "only once");
            provider.send(KernelEvent.withCorrelation("capability.result", "{\"result\":\"ok\"}", "wiki", work.correlationId(), work.sessionId()));
            KernelEvent r = caller.await("capability.result", 3_000);
            check(r != null && "corr-1".equals(r.correlationId()), "the caller is answered with its correlationId");
            check(caller.await("capability.result", 400) == null, "once");
        }
    }

    static class TestKernel implements AutoCloseable {
        final Kernel kernel = new Kernel();
        final Path   dir;
        final List<Client> clients = new CopyOnWriteArrayList<>();
        Thread thread;

        TestKernel(Path dir) { this.dir = dir; }

        static TestKernel start(List<String> interceptors) throws Exception {
            return start(interceptors, Files.createTempDirectory("mk8scan"));
        }

        static TestKernel start(List<String> interceptors, Path scanRoot) throws Exception {
            Path dir = Files.createTempDirectory("mk8t");
            return startAt(interceptors, scanRoot, dir.resolve("k.sock"));
        }

        static TestKernel startAt(List<String> interceptors, Path scanRoot, Path socket) throws Exception {
            return startAt(interceptors, scanRoot, socket, 0);
        }

        /** {@code delayMs}: a slow machine between the interceptors' onStart() and the kernel's start. */
        static TestKernel startAt(List<String> interceptors, Path scanRoot, Path socket, long delayMs) throws Exception {
            var tk = new TestKernel(socket.getParent());
            tk.kernel.socketPath = socket;
            var bus    = new KernelBusImpl(tk.kernel);
            var config = new KernelConfig(scanRoot, tk.dir.resolve("logs"));
            var list   = new ArrayList<EventInterceptor>();
            for (String name : interceptors) {
                var ix = Kernel.instantiate(Class.forName(name).asSubclass(EventInterceptor.class), bus, config);
                if (ix instanceof InterceptorLifecycle lc) lc.onStart();
                list.add(ix);
            }
            tk.thread = Thread.ofVirtual().start(() -> {
                try { Thread.sleep(delayMs); tk.kernel.start(list); } catch (Exception ignored) {}
            });
            if (!KernelSocket.awaitAlive(socket, 5_000)) throw new IllegalStateException("kernel did not start");
            return tk;
        }

        Client connect(String id, String... subscribes) throws Exception {
            return connect(id, false, subscribes);
        }

        Client connect(String id, boolean observe, String... subscribes) throws Exception {
            var c = new Client(kernel.socketPath, id, observe, subscribes);
            clients.add(c);
            Thread.sleep(100); // let the kernel process the registration frame
            return c;
        }

        @Override public void close() {
            clients.forEach(Client::close);
            thread.interrupt();
        }
    }

    static class Client implements AutoCloseable {
        final SocketChannel ch;
        final OutputStream  out;
        final BlockingQueue<KernelEvent> inbox = new LinkedBlockingQueue<>();

        Client(Path socket, String id, boolean observe, String... subscribes) throws Exception {
            ch  = SocketChannel.open(StandardProtocolFamily.UNIX);
            ch.connect(UnixDomainSocketAddress.of(socket));
            out = Channels.newOutputStream(ch);
            InputStream in = Channels.newInputStream(ch);
            String reg = KernelEvent.MAPPER.writeValueAsString(Map.of("id", id, "subscribes", List.of(subscribes), "observe", observe));
            send(KernelEvent.of("plugin.register", reg, id));
            Thread.ofVirtual().start(() -> {
                try {
                    String json;
                    while ((json = KernelEvent.readFrame(in)) != null)
                        inbox.add(KernelEvent.MAPPER.readValue(json, KernelEvent.class));
                } catch (Exception ignored) {}
            });
        }

        synchronized void send(KernelEvent e) throws Exception {
            KernelEvent.writeFrame(out, KernelEvent.MAPPER.writeValueAsString(e));
        }

        /** Next event of the given type within timeoutMs, or null. */
        KernelEvent await(String type, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            for (long left; (left = deadline - System.currentTimeMillis()) > 0; ) {
                KernelEvent e = inbox.poll(left, TimeUnit.MILLISECONDS);
                if (e != null && e.type().equals(type)) return e;
            }
            return null;
        }

        @Override public void close() {
            try { ch.close(); } catch (IOException ignored) {}
        }
    }
}
