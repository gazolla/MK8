// Shared helper — included via //SOURCES by tools that read secrets from the vault.
// No JBang header (not an entry point). Depends only on KernelEvent (provided by the
// including tool's //SOURCES).
//
// Usage in a generated tool:
//     //SOURCES ../SecretClient.java
//     String password = SecretClient.get("EMAIL_SMTP_PASSWORD");
//
// It opens a short-lived UDS connection to the kernel, invokes the vault's secret.get
// capability and returns the value, read again on every call (a secret the owner corrects takes
// effect at once — a cache kept the old value while the plugin stayed alive). Returns null if the
// secret is absent — the tool should then publish a capability.error telling the user to provide it.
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

public final class SecretClient {

    private static final long TIMEOUT_MS = 10_000;

    private SecretClient() {}

    /** Fetch a secret by key from the vault (capability secret.get), on every call: never cached. */
    public static String get(String key) {
        try {
            return fetch(key);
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
