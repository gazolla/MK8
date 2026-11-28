// Shared helper — included via //SOURCES by tools that read secrets from the vault.
// No JBang header (not an entry point). Depends only on KernelEvent (provided by the
// including tool's //SOURCES).
//
// Usage in a generated tool:
//     //SOURCES ../SecretClient.java
//     String password = SecretClient.get("EMAIL_SMTP_PASSWORD");
//
// It opens a short-lived UDS connection to the kernel, invokes the vault's secret.get
// capability, returns the value (cached after first fetch). Returns null if the secret
// is absent — the tool should then publish a capability.error telling the user to provide it.
//SOURCES KernelClient.java

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class SecretClient {

    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static final long TIMEOUT_MS = 10_000;

    private SecretClient() {}

    /** Fetch a secret by key from the vault (capability secret.get). Cached after first hit. */
    public static String get(String key) {
        String cached = CACHE.get(key);
        if (cached != null) return cached;
        try {
            String v = fetch(key);
            if (v != null) CACHE.put(key, v);
            return v;
        } catch (Exception e) {
            System.err.println("[SECRET-CLIENT] fetch failed for " + key + ": " + e.getMessage());
            return null;
        }
    }

    private static String fetch(String key) throws Exception {
        KernelClient.Reply r = KernelClient.invoke("secret.get", Map.of("key", key), TIMEOUT_MS);
        if (r == null || !r.ok()) return null;
        JsonNode p = KernelEvent.MAPPER.readTree(r.payload());
        return p.has("result") ? p.get("result").asText() : null;
    }
}
