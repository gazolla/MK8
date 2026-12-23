///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//DEPS dev.langchain4j:langchain4j:0.36.2
//DEPS dev.langchain4j:langchain4j-open-ai:0.36.2
//DEPS org.slf4j:slf4j-simple:2.0.9
//DEPS org.xerial:sqlite-jdbc:3.46.1.3
//SOURCES ../kernel/KernelEvent.java
//SOURCES ../kernel/Log.java
//SOURCES ../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../helpers/PqTls.java
//SOURCES AgentConfig.java
//SOURCES SkillLoader.java
//SOURCES SessionStore.java
//SOURCES LlmEndpoints.java
//SOURCES LlmProviders.java
//SOURCES AgentCore.java
//SOURCES MissionRunner.java
//SOURCES CapabilityRouter.java
//SOURCES BlackboardClient.java

import java.io.OutputStream;
import java.util.concurrent.Executors;

/**
 * Agent — JBang entry point for all MK8 agents (structural runtime, shared by every
 * project's agent personas).
 *
 * Static shell only: main() initialises AgentCore and the event loop;
 * handle() delegates every incoming frame to AgentCore.dispatch().
 *
 * Launch with the persona directory as the first argument, e.g.:
 *   jbang agent/Agent.java projects/<project>/agents/<agent>
 *
 * The persona directory holds only plugin.json + persona/skill .md files (no .java).
 *
 * A custom event loop is used instead of PluginBase.run() because the agent needs a
 * post-connect startup hook (core.start) to register capabilities and open the
 * SQLite session store before the read loop begins.
 */
public class Agent {

    static AgentCore core;

    public static void main(String[] args) throws Exception {
        KernelEvent.initLogging();
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "debug");
        PqTls.enable();                                            // before the first call to a model
        core = new AgentCore(args);
        PluginBoot.connectAndRun(KernelEvent.DEFAULT_SOCKET, core.config.plugin(), (in, out) -> {
            core.start(out);
            var executor = Executors.newVirtualThreadPerTaskExecutor();
            String json;
            while ((json = KernelEvent.readFrame(in)) != null) {
                final String j = json;
                final KernelEvent ev = parseEvent(j);
                inOrder(promptSession(ev), () -> handle(ev, j, out), executor);
            }
        });
    }

    /** The open tail of each session's prompt queue; removed once the session goes idle. */
    static final java.util.Map<String, java.util.concurrent.CompletableFuture<Void>> turns =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Runs {@code task} on {@code executor}. Tasks of one session run one after another, in the
     * order this method was called — the order the frames came off the socket — and tasks of
     * different sessions (or with no session) run at once. Without it, two prompts of one
     * conversation sent back to back could be answered in the inverse order (each event had its
     * own thread and raced for the session's lock): docs/concorrencia.md, L2/C3.
     */
    static void inOrder(String session, Runnable task, java.util.concurrent.Executor executor) {
        if (session == null) { executor.execute(task); return; }
        var mine = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
        turns.compute(session, (k, prev) -> {
            var next = (prev == null ? java.util.concurrent.CompletableFuture.<Void>completedFuture(null) : prev)
                    .thenRunAsync(task, executor);
            mine.set(next);
            return next;
        });
        mine.get().whenComplete((r, e) -> turns.remove(session, mine.get()));
    }

    static KernelEvent parseEvent(String json) {
        try { return KernelEvent.MAPPER.readValue(json, KernelEvent.class); }
        catch (Exception e) { return null; }
    }

    /** The session of a chat.prompt (a conversation turn); null for every other event, which never waits. */
    static String promptSession(KernelEvent ev) {
        if (ev == null || !AgentCore.EVT_CHAT_PROMPT.equals(ev.type())) return null;
        String s = ev.sessionId();
        return (s == null || s.isBlank()) ? AgentCore.DEFAULT_SESSION : s;
    }

    /** String overload kept for unit tests and direct JSON checks (fast-path skips non-prompt frames). */
    static String promptSession(String json) {
        if (json == null || !json.contains("\"chat.prompt\"")) return null;
        return promptSession(parseEvent(json));
    }

    /** One event. Nothing that escapes it may vanish: the executor's Future would swallow it unseen. */
    static void handle(KernelEvent ev, String json, OutputStream out) {
        try {
            if (ev != null) core.dispatch(ev, out);
            else core.dispatch(json, out);
        } catch (Throwable t) {
            core.logError("event dropped by " + t + " — event: " + AgentCore.truncate(json, 200));
            t.printStackTrace();
        }
    }
}
