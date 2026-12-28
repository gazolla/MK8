///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//SOURCES App.java

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;

/**
 * TeamReport — the team's indicators (KPIs), per agent and for the team, from the logs.
 *
 * The agent runtime writes one line per delegation (agent/MissionRunner.teamLine):
 *   [TEAM] from=creator to=agent.code.review ms=93120 outcome=rejected mode=task
 * outcome: ok · rejected (a review said no) · sbar (a failure report) · timeout · error.
 * mode: chat (the owner waits on it) · background (a one-task workflow) · task (inside a mission).
 *
 * Usage:
 *   jbang mk8 report <app>                      all of projects/<app>/logs
 *   jbang mk8 report <app> --since 2026-12-04
 *   jbang launcher/TeamReport.java --logs <dir>
 *
 * A capability with 3 or more calls and half of them failed (sbar, error, timeout) is flagged:
 * replacing its model or rewriting its prompt is the owner's decision, never automatic.
 */
public class TeamReport {

    static final Pattern LINE = Pattern.compile(
            "^\\[(\\S+ \\S+)\\].*\\[TEAM\\] from=(\\S+) to=(\\S+) ms=(\\d+) outcome=(\\w+) mode=(\\w+)");
    static final long HELD_MS = 60_000;          // the owner waiting longer than this is "chat held"

    record Call(String at, String from, String to, long ms, String outcome, String mode) {
        boolean failed() { return outcome.equals("sbar") || outcome.equals("error") || outcome.equals("timeout"); }
    }

    public static void main(String[] args) throws Exception {
        Path logs = null; String since = "";
        for (int i = 0; i < args.length; i++) {
            try {
                if (args[i].equals("--logs"))       logs  = Path.of(App.value(args, i++));
                else if (args[i].equals("--since")) since = App.value(args, i++);
            } catch (IllegalArgumentException e) {
                System.err.println("mk8 report: " + e.getMessage() + "\nusage: jbang mk8 report <app> [--since YYYY-MM-DD] [--logs <folder>]");
                System.exit(2);
            }
        }
        if (logs == null) {
            Path root = App.mk8Root(Path.of(System.getProperty("user.dir")));
            if (root == null) throw new IllegalStateException("run inside the MK8 folder, or give --logs <dir>");
            logs = App.dir(root, args).resolve("logs");
        }
        List<Call> calls = read(logs, since);
        System.out.print(report(calls));
    }

    /** Every [TEAM] line of the component logs, once, oldest first. system.log is skipped: it repeats
     *  the agents' lines (with its own timestamp); a line is also kept once per second and content. */
    static List<Call> read(Path dir, String since) throws Exception {
        Set<String> seen = new HashSet<>();
        List<Call> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".log") && !p.getFileName().toString().equals("system.log")).toList()) {
                for (String l : Files.readAllLines(f, StandardCharsets.ISO_8859_1)) {   // never fails on a byte
                    Call c = parse(l);
                    if (c != null && c.at().compareTo(since) >= 0 && seen.add(key(c))) out.add(c);
                }
            }
        }
        out.sort(Comparator.comparing(Call::at));
        return out;
    }

    static String key(Call c) { return c.at().substring(0, Math.min(19, c.at().length())) + c.from() + c.to() + c.ms() + c.outcome() + c.mode(); }

    static Call parse(String line) {
        Matcher m = LINE.matcher(line);
        return m.find() ? new Call(m.group(1), m.group(2), m.group(3), Long.parseLong(m.group(4)), m.group(5), m.group(6)) : null;
    }

    static String report(List<Call> calls) {
        StringBuilder s = new StringBuilder();
        if (calls.isEmpty()) return "No [TEAM] lines yet: the indicators start with the first delegation.\n";
        s.append("── Team report: ").append(calls.size()).append(" delegations, ")
         .append(calls.getFirst().at(), 0, 16).append(" → ").append(calls.getLast().at(), 0, 16).append(" ──\n\n");

        s.append(String.format("%-26s %5s %4s %4s %4s %4s %4s %7s %7s%n",
                "Asked (capability)", "calls", "ok", "rej", "sbar", "err", "tout", "avg s", "max s"));
        Map<String, List<Call>> byTo = new TreeMap<>(calls.stream().collect(Collectors.groupingBy(Call::to)));
        List<String> flags = new ArrayList<>();
        byTo.forEach((to, cs) -> {
            s.append(String.format("%-26s %5d %4d %4d %4d %4d %4d %7.0f %7.0f%n", to, cs.size(),
                    count(cs, "ok"), count(cs, "rejected"), count(cs, "sbar"), count(cs, "error"), count(cs, "timeout"),
                    cs.stream().mapToLong(Call::ms).average().orElse(0) / 1000.0,
                    cs.stream().mapToLong(Call::ms).max().orElse(0) / 1000.0));
            long failed = cs.stream().filter(Call::failed).count();
            if (cs.size() >= 3 && failed * 2 >= cs.size())
                flags.add(to + ": " + failed + " of " + cs.size() + " failed — review its model or prompt (owner's decision)");
        });

        s.append(String.format("%n%-26s %5s %5s %5s %5s%n", "Asking (agent)", "calls", "chat", "bg", "task"));
        new TreeMap<>(calls.stream().collect(Collectors.groupingBy(Call::from))).forEach((from, cs) ->
                s.append(String.format("%-26s %5d %5d %5d %5d%n", from, cs.size(),
                        mode(cs, "chat"), mode(cs, "background"), mode(cs, "task"))));

        List<Call> held = calls.stream().filter(c -> c.mode().equals("chat") && c.ms() > HELD_MS).toList();
        long failed = calls.stream().filter(Call::failed).count();
        s.append("\nTeam\n");
        s.append(String.format("  chat held over %ds: %d time(s), %.1f min in all (goal: none)%n", HELD_MS / 1000, held.size(),
                held.stream().mapToLong(Call::ms).sum() / 60_000.0));
        s.append(String.format("  failed delegations: %d of %d (%.0f%%)%n", failed, calls.size(), failed * 100.0 / calls.size()));
        s.append(String.format("  background work started: %d%n", mode(calls, "background")));
        if (!flags.isEmpty()) { s.append("\nTo review\n"); flags.forEach(f -> s.append("  ⚠ ").append(f).append('\n')); }
        return s.toString();
    }

    static long count(List<Call> cs, String outcome) { return cs.stream().filter(c -> c.outcome().equals(outcome)).count(); }
    static long mode(List<Call> cs, String mode)     { return cs.stream().filter(c -> c.mode().equals(mode)).count(); }
}
