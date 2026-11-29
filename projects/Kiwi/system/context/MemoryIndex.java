// Included via //SOURCES by ContextPlugin.java. No JBang header (not an entry point).
// Needs org.xerial:sqlite-jdbc on the classpath (declared by the including entry point).

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MemoryIndex — full-text search (SQLite FTS5) over the steward's journal.
 *
 * Journal.md is the source of truth (human-readable, append-only); this index is derived from
 * it. Only ContextPlugin writes either, under one lock, so they cannot diverge: each new entry
 * goes to both, and {@link #sync} rebuilds the index from the journal whenever the counts differ
 * (a crash between the two writes, a deleted database, a journal from before the index existed).
 *
 * Accents are folded (unicode61 remove_diacritics 2) and every query word is a prefix, so
 * "relatorio cripto" finds "Relatório de criptomoedas". Results are ranked by bm25.
 */
final class MemoryIndex implements AutoCloseable {

    /** One journal entry. */
    record Entry(String ts, String kind, String content) {}

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]{2,}");
    private final Connection conn;

    private MemoryIndex(Connection conn) { this.conn = conn; }

    static MemoryIndex open(Path dbFile) throws Exception {
        Files.createDirectories(dbFile.toAbsolutePath().getParent());
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("CREATE VIRTUAL TABLE IF NOT EXISTS memory USING fts5("
                     + "ts UNINDEXED, kind, content, tokenize = 'unicode61 remove_diacritics 2')");
        } catch (SQLException e) {
            c.close();
            throw e;
        }
        return new MemoryIndex(c);
    }

    synchronized int count() throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM memory")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    synchronized void add(Entry e) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO memory(ts, kind, content) VALUES (?,?,?)")) {
            ps.setString(1, e.ts()); ps.setString(2, e.kind()); ps.setString(3, e.content());
            ps.executeUpdate();
        }
    }

    /** Makes the index hold exactly {@code journal}; returns true when it had to rebuild. */
    synchronized boolean sync(List<Entry> journal) throws SQLException {
        if (count() == journal.size()) return false;
        conn.setAutoCommit(false);
        try (Statement st = conn.createStatement()) {
            st.execute("DELETE FROM memory");
            for (Entry e : journal) add(e);
            conn.commit();
        } catch (SQLException ex) {
            conn.rollback();
            throw ex;
        } finally {
            conn.setAutoCommit(true);
        }
        return true;
    }

    /** The {@code k} entries most relevant to {@code query} (any word, as prefix), best first. */
    synchronized List<Entry> search(String query, int k) throws SQLException {
        String match = matchExpression(query);
        if (match.isEmpty()) return List.of();
        List<Entry> found = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT ts, kind, content FROM memory WHERE memory MATCH ? ORDER BY bm25(memory) LIMIT ?")) {
            ps.setString(1, match);
            ps.setInt(2, k);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) found.add(new Entry(rs.getString(1), rs.getString(2), rs.getString(3)));
            }
        }
        return found;
    }

    /** Free text → FTS5 expression: each word quoted (no operator injection) as a prefix, OR-ed. */
    static String matchExpression(String query) {
        StringJoiner j = new StringJoiner(" OR ");
        Matcher m = WORD.matcher(query == null ? "" : query);
        while (m.find()) j.add("\"" + m.group() + "\"*");
        return j.toString();
    }

    @Override public synchronized void close() throws SQLException { conn.close(); }
}
