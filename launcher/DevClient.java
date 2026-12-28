// Shared dev helper — included via //SOURCES by the launcher tools. No JBang header.

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * DevClient — minimal transient kernel client for the launcher tools.
 *
 * The MK7 dev CLIs connected to the kernel through the monolithic {@code Event.connectAndRun}.
 * MK8 split that into {@code KernelEvent} + {@code PluginConfig} + plugin-side {@code PluginBase};
 * since the dev tools are short-lived clients (not managed plugins) and we must NOT touch
 * {@code kernel/} or {@code agent/}, this launcher helper reimplements just the bit they need:
 * open the UDS, register as a transient subscriber, and read/write length-prefixed frames.
 *
 * Routing model (see kernel/Kernel.java#register): the FIRST frame a connection sends must be a
 * {@code plugin.register} whose payload is a config carrying {@code id} + {@code subscribes}
 * (+ optional {@code wildcardSubscribes}). The kernel then delivers every subscribed event to
 * this socket. No plugin.json on disk and no lifecycle management are involved.
 *
 * Depends only on {@code KernelEvent} (MAPPER, frame protocol, factories, DEFAULT_SOCKET).
 */
public class DevClient implements AutoCloseable {

    private final SocketChannel channel;
    private final InputStream   in;
    private final OutputStream  out;
    public  final String        clientId;

    /** Frames as they arrive: a wait on the queue can end at its deadline, a read on the socket cannot. */
    private final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
    private static final String EOF = new String("eof");           // compared by identity
    private volatile boolean ended;

    private DevClient(SocketChannel channel, String clientId) {
        this.channel  = channel;
        this.in       = Channels.newInputStream(channel);
        this.out      = Channels.newOutputStream(channel);
        this.clientId = clientId;
        Thread.ofPlatform().daemon().name("dev-client-reader").start(this::read);
    }

    private void read() {
        try { for (String json; (json = KernelEvent.readFrame(in)) != null; ) frames.add(json); }
        catch (Exception closed) { /* the end of the connection, as below */ }
        ended = true;
        frames.add(EOF);
    }

    /** Open the kernel UDS and register as a transient client routed the given subscribes. */
    public static DevClient connect(String clientId, List<String> subscribes) throws Exception {
        return connect(clientId, subscribes, false);
    }

    /** observe = true: the kernel also hands this client a copy of all routed traffic (as the dashboard). */
    public static DevClient connect(String clientId, List<String> subscribes, boolean observe) throws Exception {
        var addr = UnixDomainSocketAddress.of(Path.of(KernelEvent.DEFAULT_SOCKET));
        SocketChannel ch = SocketChannel.open(addr);
        DevClient c = new DevClient(ch, clientId);
        c.register(subscribes, observe);
        return c;
    }

    private void register(List<String> subscribes, boolean observe) throws Exception {
        ObjectNode cfg = KernelEvent.MAPPER.createObjectNode();
        cfg.put("id", clientId);
        cfg.put("type", "system");
        cfg.put("version", "1.0.0");
        if (observe) cfg.put("observe", true);
        ArrayNode subs = cfg.putArray("subscribes");
        if (subscribes != null) subscribes.forEach(subs::add);
        cfg.put("pid", ProcessHandle.current().pid());
        send(KernelEvent.of("plugin.register", KernelEvent.MAPPER.writeValueAsString(cfg), clientId));
    }

    // ── Frame I/O ───────────────────────────────────────────────────────────────

    public void send(KernelEvent ev) throws Exception {
        synchronized (out) {
            KernelEvent.writeFrame(out, KernelEvent.MAPPER.writeValueAsString(ev));
        }
    }

    /** Read the next frame and parse it, or return null on EOF. */
    public KernelEvent receive() throws Exception {
        return next(Long.MAX_VALUE);
    }

    /** The next event within {@code waitMs}; null on EOF or when the time is up. */
    private KernelEvent next(long waitMs) throws Exception {
        if (ended && frames.peek() == EOF) return null;
        String json = frames.poll(Math.max(0, waitMs), TimeUnit.MILLISECONDS);
        if (json == EOF) frames.add(EOF);                          // the next call sees the end too
        return json == null || json == EOF ? null : KernelEvent.MAPPER.readValue(json, KernelEvent.class);
    }

    /**
     * Read frames until {@code match} accepts one, the connection ends or the timeout elapses —
     * also when the kernel sends nothing at all. Returns the matching event, or null.
     */
    public KernelEvent await(long timeoutMs, Predicate<KernelEvent> match) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        KernelEvent ev;
        while ((ev = next(deadline - System.currentTimeMillis())) != null)
            if (match.test(ev)) return ev;
        return null;
    }

    /** Convenience: send one event, then await a matching reply. */
    public KernelEvent request(KernelEvent ev, long timeoutMs, Predicate<KernelEvent> match) throws Exception {
        send(ev);
        return await(timeoutMs, match);
    }

    @Override public void close() {
        try { channel.close(); } catch (Exception ignored) {}
    }
}
