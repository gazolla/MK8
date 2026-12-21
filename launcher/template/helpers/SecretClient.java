// Shared helper — included via //SOURCES by tools that read secrets from the vault.
// No JBang header (not an entry point). Depends only on KernelEvent (provided by the
// including tool's //SOURCES).
//
// Usage in a generated tool:
//     //SOURCES ../SecretClient.java
//     String password = SecretClient.get("EMAIL_SMTP_PASSWORD");
//     String mine     = SecretClient.get("EMAIL_SMTP_PASSWORD", event.sessionId());  // whose conversation
//     String key      = SecretClient.resolve("BRAVE_API_KEY", event.sessionId());    // the vault, then .env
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
        return get(key, null);
    }

    /**
     * The same, asked in the conversation {@code sessionId} (the one of the event the tool answers;
     * null: none). The vault then picks whose account it is — a person's own key or the house's,
     * as the plugin's manifest declares — never the tool or the model.
     */
    public static String get(String key, String sessionId) {
        try {
            return fetch(key, sessionId);
        } catch (Exception e) {
            System.err.println("[SECRET-CLIENT] fetch failed for " + key + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * The one way a plugin reads a key it declares in "secrets" (platform 1.0.4): the vault first
     * (asked in the conversation {@code sessionId}: a person's own key there, or the house's), then
     * the environment — the kernel passes a declared house key on from .env, never a person's own.
     * "-" means none (the owner skipped it). Null when neither has it.
     */
    public static String resolve(String key, String sessionId) {
        return pick(get(key, sessionId), key);
    }

    public static String resolve(String key) { return resolve(key, null); }

    /** What the vault gave (null, blank or "-": none), else the environment's; null when neither. */
    public static String pick(String fromVault, String key) {
        if (fromVault != null && !fromVault.isBlank() && !"-".equals(fromVault.strip())) return fromVault.strip();
        String env = System.getenv(key);
        return env != null && !env.isBlank() && !"-".equals(env.strip()) ? env.strip() : null;
    }

    private static String fetch(String key, String sessionId) throws Exception {
        KernelClient.Reply r = KernelClient.invoke("secret.get", Map.of("key", key), TIMEOUT_MS, sessionId);
        if (r == null || !r.ok()) return null;
        JsonNode p = KernelEvent.MAPPER.readTree(r.payload());
        return p.has("result") ? p.get("result").asText() : null;
    }
}
