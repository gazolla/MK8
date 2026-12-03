// Shared helper — outbound HTTP for Kiwi tools that fetch a URL chosen by the caller (an LLM,
// a feed, a redirect). No JBang header (not an entry point). No dependency beyond the JDK.
//
// Guards against SSRF: a URL may only reach the public internet. Every hop — the first URL and
// each redirect — is checked: the host must not resolve to a loopback, private, link-local,
// carrier-grade NAT, multicast or unspecified address (so not the dashboard on localhost, not
// the router, not cloud metadata at 169.254.169.254). Redirects are followed here, not by the
// HttpClient, so a public URL cannot bounce to an internal one.
// MK8_NET_ALLOW_PRIVATE=true lifts the address check (testing against a local server).
//
// Usage:
//     //SOURCES ../../helpers/Net.java
//     HttpResponse<String> r = Net.get(URI.create(url), u -> HttpRequest.newBuilder(u)
//             .timeout(Duration.ofSeconds(30)), HttpResponse.BodyHandlers.ofString());
//
// Known limit: the address is resolved here and again by the HttpClient, so a DNS server that
// answers differently the second time (DNS rebinding) is not caught.

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Function;

public final class Net {

    public static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    static final int MAX_REDIRECTS = 5;
    static final boolean ALLOW_PRIVATE = "true".equalsIgnoreCase(System.getenv("MK8_NET_ALLOW_PRIVATE"));

    static {
        // Retain positive DNS resolutions long enough for requirePublic -> CLIENT.send (anti-rebinding TOCTOU)
        String ttl = java.security.Security.getProperty("networkaddress.cache.ttl");
        if (ttl == null || "0".equals(ttl) || "-1".equals(ttl)) {
            java.security.Security.setProperty("networkaddress.cache.ttl", "30");
        }
    }

    private Net() {}

    /** Bounded BodyHandler that refuses payloads exceeding {@code maxBytes} while streaming. */
    public static HttpResponse.BodyHandler<byte[]> limitedBytes(long maxBytes) {
        return info -> HttpResponse.BodySubscribers.mapping(
                HttpResponse.BodySubscribers.ofInputStream(),
                in -> {
                    try (in) {
                        var baos = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[16 * 1024];
                        long total = 0;
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            total += n;
                            if (total > maxBytes) {
                                throw new java.io.UncheckedIOException(
                                        new IOException("response exceeds " + maxBytes + " bytes limit"));
                            }
                            baos.write(buf, 0, n);
                        }
                        return baos.toByteArray();
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
    }

    /** GET {@code uri}, following up to 5 redirects, each hop checked by {@link #requirePublic}. */
    public static <T> HttpResponse<T> get(URI uri, Function<URI, HttpRequest.Builder> request,
                                          HttpResponse.BodyHandler<T> handler) throws IOException, InterruptedException {
        for (int hop = 0; ; hop++) {
            requirePublic(uri);
            HttpResponse.BodyHandler<T> h = info -> isRedirect(info.statusCode())
                    ? HttpResponse.BodySubscribers.replacing(null) : handler.apply(info);
            HttpResponse<T> resp = CLIENT.send(request.apply(uri).GET().build(), h);
            if (!isRedirect(resp.statusCode())) return resp;
            if (hop >= MAX_REDIRECTS) throw new IOException("too many redirects (" + MAX_REDIRECTS + ") from " + uri);
            String location = resp.headers().firstValue("Location").orElse(null);
            if (location == null) throw new IOException("HTTP " + resp.statusCode() + " without Location from " + uri);
            uri = uri.resolve(location.trim());
        }
    }

    /** http(s) only, and the host must resolve to public addresses only. */
    public static void requirePublic(URI uri) throws IOException {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https"))
            throw new IllegalArgumentException("Only http/https URLs are supported: " + uri);
        String host = uri.getHost();
        if (host == null || host.isBlank()) throw new IllegalArgumentException("URL without a host: " + uri);
        if (ALLOW_PRIVATE) return;
        for (InetAddress a : InetAddress.getAllByName(host))
            if (!isPublic(a))
                throw new SecurityException("blocked: " + host + " is a local or private network address ("
                        + a.getHostAddress() + "); only public internet URLs are allowed");
    }

    static boolean isPublic(InetAddress a) {
        if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (a instanceof Inet6Address) {
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff, b2 = b[2] & 0xff, b3 = b[3] & 0xff;
            if ((b0 & 0xfe) == 0xfc) return false;                           // fc00::/7 unique local
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0d && b3 == 0xb8) return false; // 2001:db8::/32 doc
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return false; // 2001::/32 Teredo
            if (b0 == 0x20 && b1 == 0x02) return false;                      // 2002::/16 6to4
            if (b0 == 0x00 && b1 == 0x64 && b2 == 0xff && b3 == 0x9b) return false; // 64:ff9b::/96 NAT64
            return true;
        }
        int b0 = b[0] & 0xff, b1 = b[1] & 0xff, b2 = b[2] & 0xff;
        if (b0 == 0 || b0 >= 224) return false;                              // 0.0.0.0/8, multicast, 240.0.0.0/4 reserved
        if (b0 == 100 && b1 >= 64 && b1 < 128) return false;                 // 100.64.0.0/10 CGNAT
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) return false;      // 192.0.0.0/24, 192.0.2.0/24 TEST-NET-1
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return false;               // 198.18.0.0/15 benchmarking
        if (b0 == 198 && b1 == 51 && b2 == 100) return false;                // 198.51.100.0/24 TEST-NET-2
        if (b0 == 203 && b1 == 0 && b2 == 113) return false;                 // 203.0.113.0/24 TEST-NET-3
        return true;
    }

    static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }
}
