// Shared helper — included via //SOURCES by Kiwi code that needs a one-off request/reply with a
// kernel outside its own event loop (SecretClient, the plugin installer's smoke gate).
// No JBang header (not an entry point). Depends only on KernelEvent.

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * KernelClient — invoke one capability on a kernel and wait for its answer, over a short-lived
 * connection. Uses only the public contract: plugin.register, capability.invoke, and the
 * capability.result / capability.error routed back by correlationId.
 */
public final class KernelClient {

    /** The answer: type is "capability.result" or "capability.error"; payload is its JSON payload. */
    public record Reply(String type, String payload) {
        public boolean ok() { return "capability.result".equals(type); }
    }

    private KernelClient() {}

    /** Separator between the owning plugin's id and the connection's suffix (kernel side: SecurityInterceptor). */
    static final String CLIENT_SEP = ".client-";
    /**
     * The plugin this process is — the id in ./plugin.json (plugins run in their own folder) — so the
     * kernel's access rules judge this connection as that plugin; "kernel-client" outside a plugin.
     */
    static final String SELF = selfId();

    static String selfId() {
        try {
            String id = KernelEvent.MAPPER.readTree(Path.of("plugin.json").toFile()).path("id").asText("");
            return id.isBlank() ? "kernel-client" : id;
        } catch (Exception e) { return "kernel-client"; }
    }

    /** Invokes {@code capability} with {@code input} on the kernel at {@code socket}; null on timeout. */
    public static Reply invoke(Path socket, String capability, Object input, long timeoutMs) throws Exception {
        return invoke(socket, capability, input, timeoutMs, null);
    }

    /**
     * The same, asked in the conversation {@code sessionId} (null: none) — the kernel then treats
     * the call as that conversation's (e.g. an access policy says whose it is).
     */
    public static Reply invoke(Path socket, String capability, Object input, long timeoutMs, String sessionId) throws Exception {
        try (SocketChannel ch = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            OutputStream out = Channels.newOutputStream(ch);
            InputStream  in  = Channels.newInputStream(ch);
            String id = SELF + CLIENT_SEP + UUID.randomUUID().toString().substring(0, 8);

            // First frame must be a registration (the kernel routes the targeted reply back to us).
            ObjectNode cfg = KernelEvent.MAPPER.createObjectNode();
            cfg.put("id", id);
            cfg.putArray("subscribes"); // none needed — the reply is targeted by correlationId
            KernelEvent.writeFrame(out, KernelEvent.MAPPER.writeValueAsString(
                    KernelEvent.of("plugin.register", KernelEvent.MAPPER.writeValueAsString(cfg), id)));

            String corrId  = UUID.randomUUID().toString();
            String payload = KernelEvent.MAPPER.writeValueAsString(Map.of("name", capability, "input", input));
            KernelEvent.writeFrame(out, KernelEvent.MAPPER.writeValueAsString(
                    KernelEvent.withCorrelation("capability.invoke", payload, id, corrId, sessionId)));

            var reply = new CompletableFuture<Reply>();
            Thread reader = Thread.ofVirtual().start(() -> {
                try {
                    String json;
                    while ((json = KernelEvent.readFrame(in)) != null) {
                        KernelEvent ev = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
                        if (corrId.equals(ev.correlationId())
                                && ev.type().startsWith("capability.") && !ev.type().equals("capability.invoke")) {
                            reply.complete(new Reply(ev.type(), ev.payload()));
                            return;
                        }
                    }
                } catch (Exception ignored) {}
                reply.complete(null);
            });
            try {
                return reply.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                return null;
            } finally {
                reader.interrupt();
            }
        }
    }

    /** Same as {@link #invoke(Path, String, Object, long)} on the default kernel socket. */
    public static Reply invoke(String capability, Object input, long timeoutMs) throws Exception {
        return invoke(Path.of(KernelEvent.DEFAULT_SOCKET), capability, input, timeoutMs, null);
    }

    /** Same as {@link #invoke(Path, String, Object, long, String)} on the default kernel socket. */
    public static Reply invoke(String capability, Object input, long timeoutMs, String sessionId) throws Exception {
        return invoke(Path.of(KernelEvent.DEFAULT_SOCKET), capability, input, timeoutMs, sessionId);
    }
}
