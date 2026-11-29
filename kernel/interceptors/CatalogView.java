// Shared file — included via //SOURCES in Kernel.java. No JBang header.

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * CatalogView — an interceptor's private view of the scanned catalog.
 *
 * PluginInterceptor publishes one system.catalog.entry per capability and then
 * system.catalog.ready. Every interceptor that needs catalog data keeps its own view:
 * entries are staged while a scan is in progress and swapped in, all at once, on ready —
 * so a refresh never exposes a half-built catalog and removed plugins disappear.
 * Interceptors share this helper, never each other.
 */
final class CatalogView<V> {

    private final Map<String, V> staging = new ConcurrentHashMap<>();
    private volatile Map<String, V> live = Map.of();

    /** Records one entry of the scan in progress (system.catalog.entry). */
    void stage(String key, V value) { staging.put(key, value); }

    /** Makes the staged scan the live view (system.catalog.ready). */
    void commit() {
        live = Map.copyOf(staging);
        staging.clear();
    }

    V get(String key)           { return live.get(key); }
    Collection<V> values()      { return live.values(); }
}
