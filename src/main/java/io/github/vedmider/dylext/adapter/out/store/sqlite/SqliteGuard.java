package io.github.vedmider.dylext.adapter.out.store.sqlite;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pre-open check of the SQLite index file (specs/S3.3): a corrupt, half-migrated or too-new file is moved aside and
 * the repos it indexed are reported so they can be rebuilt from Git. Valid only because this index is derived data.
 */
public final class SqliteGuard {

    public enum Status { NEW, OK, QUARANTINED }

    public record Outcome(Status status, String reason, Path quarantined, Map<String, String> repos) {
    }

    private SqliteGuard() {}

    public static Outcome check(Path db, int knownSchemaVersion) {
        if (!Files.exists(db)) {
            return new Outcome(Status.NEW, null, null, Map.of());
        }
        Map<String, String> repos = new LinkedHashMap<>(registry(db));
        String problem;
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
             Statement st = c.createStatement()) {
            problem = problem(st, knownSchemaVersion);
            if (problem != null) {
                repos.putAll(reposOf(st));
            }
        } catch (SQLException e) {
            problem = "not a readable SQLite database: " + e.getMessage();
        }
        if (problem == null) {
            return new Outcome(Status.OK, null, null, repos);
        }
        return new Outcome(Status.QUARANTINED, problem, quarantine(db), repos);
    }

    private static String problem(Statement st, int knownSchemaVersion) throws SQLException {
        try (ResultSet rs = st.executeQuery("PRAGMA quick_check")) {
            String verdict = rs.next() ? rs.getString(1) : "no result";
            if (!"ok".equalsIgnoreCase(verdict)) {
                return "integrity check failed: " + verdict;
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT count(*) FROM sqlite_master WHERE type = 'table' "
                + "AND name = 'flyway_schema_history'")) {
            if (!rs.next() || rs.getInt(1) == 0) {
                return null;   // never migrated: Flyway will create the schema
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT count(*) FROM flyway_schema_history WHERE NOT success")) {
            if (rs.next() && rs.getInt(1) > 0) {
                return "a migration failed earlier (half-migrated schema)";
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT max(CAST(version AS INTEGER)) FROM flyway_schema_history")) {
            int applied = rs.next() ? rs.getInt(1) : 0;
            if (applied > knownSchemaVersion) {
                return "schema version " + applied + " is newer than this build (" + knownSchemaVersion + ")";
            }
        }
        return null;
    }

    private static Map<String, String> reposOf(Statement st) {
        Map<String, String> out = new LinkedHashMap<>();
        try (ResultSet rs = st.executeQuery("SELECT repo, root FROM repo_state")) {
            while (rs.next()) {
                out.put(rs.getString(1), rs.getString(2));
            }
        } catch (SQLException unreadable) {
            // the registry file is the fallback
        }
        return out;
    }

    /** {@code <db>.repos}: one {@code repo<TAB>root} per line, refreshed by a running instance. */
    public static Path registryOf(Path db) {
        return db.resolveSibling(db.getFileName() + ".repos");
    }

    static Map<String, String> registry(Path db) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(registryOf(db))) {
                int tab = line.indexOf('\t');
                if (tab > 0) {
                    out.put(line.substring(0, tab), line.substring(tab + 1));
                }
            }
        } catch (IOException missing) {
            // no registry yet
        }
        return out;
    }

    /** S5.30: drops {@code <db>.corrupt-<epoch ms>[-wal|-shm]} files older than {@code retentionMs}; returns the count. */
    public static int removeOldQuarantines(Path db, long retentionMs, long now) {
        String prefix = db.getFileName() + ".corrupt-";
        int removed = 0;
        try (var files = Files.list(db.toAbsolutePath().getParent())) {
            for (Path p : files.toList()) {
                String name = p.getFileName().toString();
                if (!name.startsWith(prefix)) {
                    continue;
                }
                String stamp = name.substring(prefix.length()).replaceAll("-(wal|shm)$", "");
                if (stamp.chars().allMatch(Character::isDigit) && !stamp.isEmpty()
                        && now - Long.parseLong(stamp) > retentionMs && Files.deleteIfExists(p)) {
                    removed++;
                }
            }
        } catch (IOException | RuntimeException e) {
            return removed;   // a listing failure only skips the cleanup
        }
        return removed;
    }

    private static Path quarantine(Path db) {
        Path target = db.resolveSibling(db.getFileName() + ".corrupt-" + System.currentTimeMillis());
        try {
            Files.move(db, target, StandardCopyOption.ATOMIC_MOVE);
            for (String side : new String[] {"-wal", "-shm"}) {
                Path p = db.resolveSibling(db.getFileName() + side);
                if (Files.exists(p)) {
                    Files.move(p, target.resolveSibling(target.getFileName() + side));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot quarantine " + db, e);
        }
        return target;
    }
}
