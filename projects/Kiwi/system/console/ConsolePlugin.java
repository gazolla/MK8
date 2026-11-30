///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/Channel.java

import java.io.*;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ConsolePlugin — the terminal channel of the Kiwi distro.
 *
 * A channel under the shared contract (helpers/Channel.java): the local user is the owner, one
 * conversation ("local", session console-local); only that session's answers are shown, plus
 * owner notifications. Secret capture, /help, /reset and /cancel come from the contract; /quit
 * exits. Timestamps are suppressed so the terminal stays clean.
 */
public class ConsolePlugin {

    static final String SOURCE_ID    = "console";
    static final String CONVERSATION = "local";
    static final String OWNER        = CONVERSATION;   // allowed user = its private conversation, as in Telegram

    final AtomicBoolean started = new AtomicBoolean(false);
    volatile OutputStream bus;

    /** The terminal; one conversation, so the conversation argument is ignored. */
    static final Channel.Surface SURFACE = new Channel.Surface() {
        @Override public void text(String c, String text)       { printStatus("\n" + text); prompt(); }
        @Override public void thinking(String c, String status) { printStatus("\n🤔 " + status); }
        @Override public void typing(String c, String chunk)    { if (!chunk.isEmpty()) printRaw(chunk); }
        @Override public void response(String c, String text)   { printResponse(text); }
        @Override public void file(String c, Path f)            { printStatus("📎 " + f.getFileName() + " — " + f); prompt(); }
    };

    final Channel channel = new Channel(SOURCE_ID, OWNER, SURFACE, () -> bus);

    public static void main(String[] args) throws Exception {
        System.setProperty("mk8.logging.redirected", "true"); // stdout is the user-facing terminal
        new ConsolePlugin().start();
    }

    void start() throws Exception {
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, this::handle);
    }

    void handle(String json, OutputStream out) throws Exception {
        bus = out;
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        if ("plugin.ready".equals(event.type())) {
            if (started.compareAndSet(false, true)) {
                channel.session(CONVERSATION);                  // the owner's conversation exists from the start
                Thread.ofVirtual().start(this::readInput);
            }
            return;
        }
        channel.handle(event);
    }

    void readInput() {
        try (var reader = new BufferedReader(new InputStreamReader(System.in))) {
            printBanner();
            prompt();
            for (String raw; (raw = reader.readLine()) != null; ) {
                String line = raw.trim();
                if (line.equalsIgnoreCase("/quit") || line.equalsIgnoreCase("/exit")) {
                    printStatus("Goodbye!");
                    System.exit(0);
                }
                if (line.isEmpty()) { prompt(); continue; }
                channel.inbound(CONVERSATION, OWNER, raw, null);
            }
        } catch (Exception e) {
            System.err.println("[CONSOLE] Input error: " + e.getMessage());
        }
    }

    // ── Output helpers (synchronized to avoid interleaving with agent output) ──

    static synchronized void printBanner() {
        System.out.println("╔══════════════════════════════════════════╗");
        System.out.println("║        Kiwi  —  type to chat             ║");
        System.out.println("║        /help · /reset · /quit            ║");
        System.out.println("╚══════════════════════════════════════════╝");
        System.out.println();
    }

    static synchronized void printResponse(String response) {
        System.out.println("\n🤖  " + response.replace("\n", "\n    ") + "\n");
        prompt();
    }

    static synchronized void printStatus(String msg) { System.out.println(msg); }

    static synchronized void printRaw(String text) { System.out.print(text); System.out.flush(); }

    static synchronized void prompt() { System.out.print("> "); System.out.flush(); }
}
