//JAVA 26+

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Throwaway proof (removed before the merge): a random key kept by the system's own store, never on a command line. */
public class KeyProbe {
    static final boolean MAC = System.getProperty("os.name").startsWith("Mac");
    static final String SERVICE = "mk8-vault-probe";

    record Out(int code, String text) {}

    static Out run(String input, String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var w = p.getOutputStream()) { w.write(input.getBytes(StandardCharsets.UTF_8)); } catch (IOException ignored) {}
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroyForcibly(); return new Out(-1, ""); }
        return new Out(p.exitValue(), out);
    }

    static int store(String id, String key) throws Exception {
        return MAC ? run("add-generic-password -U -s " + SERVICE + " -a " + id + " -w " + key + "\n", "/usr/bin/security", "-i").code()
                   : run(key, "secret-tool", "store", "--label=MK8 vault key", "service", SERVICE, "account", id).code();
    }

    static Out read(String id) throws Exception {
        return MAC ? run("", "/usr/bin/security", "find-generic-password", "-s", SERVICE, "-a", id, "-w")
                   : run("", "secret-tool", "lookup", "service", SERVICE, "account", id);
    }

    public static void main(String[] a) throws Exception {
        if (a.length > 0) {                                        // second process: the key is still there, equal to the hash given
            Out o = read(a[0]);
            boolean same = o.code() == 0 && Integer.toString(o.text().hashCode()).equals(a[1]);
            System.out.println("read by another process: " + same);
            System.exit(same ? 0 : 1);
        }
        byte[] raw = new byte[32];
        new java.security.SecureRandom().nextBytes(raw);
        String key = Base64.getEncoder().encodeToString(raw), id = UUID.randomUUID().toString();
        long t = System.nanoTime();
        int code = store(id, key);
        Out back = read(id);
        boolean same = back.code() == 0 && back.text().equals(key);
        System.out.println("store exit " + code + ", read back equal: " + same + ", ms " + (System.nanoTime() - t) / 1_000_000);
        Out miss = read("nobody");
        System.out.println("unknown id: exit " + miss.code() + ", empty: " + miss.text().isEmpty());
        if (same) Files.writeString(Path.of("probe.args"), id + " " + key.hashCode());
        System.exit(same && (miss.code() != 0 || miss.text().isEmpty()) ? 0 : 1);
    }
}
