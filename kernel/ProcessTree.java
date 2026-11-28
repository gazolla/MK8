// Shared file — included via //SOURCES by Kernel.java (PluginInterceptor) and helpers/BootHelper.java
// (every launcher). No JBang header, no dependencies.

import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * ProcessTree — stops processes together with everything they started.
 *
 * Launch commands go through a shim (jbang, or jbang.cmd → cmd.exe on Windows) that starts the
 * real JVM as a child. Destroying only the shim would orphan that JVM, so every stop here covers
 * the whole tree: polite destroy() first, then destroyForcibly() for whatever is still alive once
 * the grace period ends. (On Windows destroy() is already forcible — there is no SIGTERM.)
 */
final class ProcessTree {

    private ProcessTree() {}

    static void stop(ProcessHandle root, long graceMs) {
        stopAll(List.of(root), graceMs);
    }

    static void stop(Process root, long graceMs) {
        stop(root.toHandle(), graceMs);
    }

    /** Stops several trees with one shared grace period (they wind down in parallel). */
    static void stopAll(Collection<ProcessHandle> roots, long graceMs) {
        List<ProcessHandle> all = roots.stream()
                .flatMap(r -> Stream.concat(r.descendants(), Stream.of(r)))
                .distinct()
                .toList();
        all.forEach(ProcessHandle::destroy);

        long deadline = System.currentTimeMillis() + graceMs;
        for (ProcessHandle h : all) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) break;
            try { h.onExit().get(left, TimeUnit.MILLISECONDS); } catch (Exception ignored) {}
        }
        all.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
    }
}
