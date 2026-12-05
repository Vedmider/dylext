package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.domain.analysis.UuidV7;
import io.github.vedmider.dylext.domain.model.FileRow;
import io.github.vedmider.dylext.domain.model.ParityResult;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.SnapshotEdge;
import io.github.vedmider.dylext.domain.model.SnapshotSymbol;
import io.github.vedmider.dylext.domain.model.Snapshot.Status;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Postgres snapshot store; a clean snapshot keeps '' as its fingerprint so the identity key stays unique. */
@Repository
public class PgSnapshotStore implements SnapshotStore {

    private static final String COLS = "snapshot_id, repo, base_revision, parent_revision, worktree_fingerprint, "
            + "status, created_at, updated_at";
    private static final RowMapper<Snapshot> MAPPER = PgSnapshotStore::map;
    private static final RowMapper<FileRow> FILE_MAPPER = (rs, i) -> new FileRow(rs.getString("snapshot_id"),
            rs.getString("repo_path"), rs.getString("language"), rs.getString("content_hash"),
            rs.getString("parse_status"), rs.getString("kind"));

    private final JdbcTemplate jdbc;

    static final int ANALYZE_EVERY = 20;
    private final java.util.concurrent.atomic.AtomicInteger publishesSinceAnalyze =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicLong analyzeRuns = new java.util.concurrent.atomic.AtomicLong();

    long analyzeRuns() {
        return analyzeRuns.get();
    }

    public PgSnapshotStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.sqlite = StoreDialect.isSqlite(jdbc);
    }

    @Override
    public Snapshot begin(String repo, String baseRevision, String worktreeFingerprint) {
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(baseRevision, "baseRevision");
        return jdbc.queryForObject("""
                INSERT INTO snapshots (snapshot_id, repo, base_revision, parent_revision, worktree_fingerprint, status)
                VALUES (?,?,?,
                        (SELECT base_revision FROM snapshots WHERE repo = ? AND status = 'READY'
                           AND base_revision <> ? ORDER BY updated_at DESC, snapshot_id DESC LIMIT 1),
                        ?,'BUILDING')
                ON CONFLICT (repo, base_revision, worktree_fingerprint) DO UPDATE
                SET updated_at = clock_timestamp(),
                    status = CASE WHEN snapshots.status = 'FAILED' THEN 'BUILDING' ELSE snapshots.status END
                RETURNING """ + " " + COLS, MAPPER, UuidV7.generate().toString(), repo, baseRevision, repo, baseRevision,
                fingerprintColumn(worktreeFingerprint));
    }

    @Override
    public void captureFiles(String snapshotId) {
        Snapshot s = find(snapshotId).orElseThrow(() -> new NoSuchElementException("snapshot " + snapshotId));
        if (s.status() != Status.BUILDING) {
            throw new IllegalStateException("snapshot " + snapshotId + " is " + s.status() + ", not BUILDING");
        }
        copyManifest(snapshotId, s.repo());
    }

    private void captured(String snapshotId, int bit) {
        jdbc.update("UPDATE snapshots SET captured = captured | ? WHERE snapshot_id = ?", bit, snapshotId);
    }

    @Override
    public boolean isComplete(String snapshotId) {
        Integer c = jdbc.query("SELECT captured FROM snapshots WHERE snapshot_id = ?", (rs, i) -> rs.getInt(1),
                snapshotId).stream().findFirst().orElse(0);
        return c == COMPLETE;
    }

    private static final int FILES = 1;
    private static final int SYMBOLS = 2;
    private static final int EDGES = 4;
    private static final int EDGE_DIMENSIONS = 8;
    private static final int COMPLETE = FILES | SYMBOLS | EDGES | EDGE_DIMENSIONS;

    private void copyManifest(String snapshotId, String repo) {
        captured(snapshotId, FILES);
        jdbc.update("DELETE FROM files WHERE snapshot_id = ?", snapshotId);
        insertManifest(snapshotId, repo, null);
    }

    // S5.35b: paths the parser output is not worth analysing as hand-written code
    static String generated(String col) {
        return "(" + col + " LIKE 'target/%' OR " + col + " LIKE '%/target/%' OR " + col + " LIKE 'build/%' OR "
                + col + " LIKE '%/build/%' OR " + col + " LIKE '%node_modules/%' OR " + col + " LIKE '%generated/%' OR "
                + col + " LIKE '%generated-sources/%' OR " + col + " LIKE '%.min.js' OR " + col + " LIKE '%\\_pb2.py' "
                + "ESCAPE '\\' OR " + col + " LIKE '%.pb.go')";
    }

    private void insertManifest(String snapshotId, String repo, String[] onlyPaths) {
        String only = onlyPaths == null ? "" : " AND file_path = ANY (?)";
        Object[] args = onlyPaths == null ? new Object[] {snapshotId, repo} : new Object[] {snapshotId, repo, onlyPaths};
        jdbc.update("INSERT INTO files (snapshot_id, repo_path, language, content_hash, parse_status, kind) "
                + "SELECT ?, file_path, language, content_hash, "
                + "CASE WHEN content_hash LIKE 'unparsed:%' THEN 'parse_error' ELSE 'parsed' END, "
                + "CASE WHEN content_hash LIKE 'unparsed:%' THEN 'parse_failed' WHEN " + generated("file_path")
                + " THEN 'generated' ELSE 'source' END "
                + "FROM symbols WHERE repo = ? AND symbol_path = '<module>'" + only
                + " ON CONFLICT (snapshot_id, repo_path) DO NOTHING", args);
        jdbc.update("INSERT INTO files (snapshot_id, repo_path, language, content_hash, parse_status, kind) "
                + "SELECT ?, file_path, language, '', 'skipped', kind FROM repo_skipped_files WHERE repo = ?" + only
                + " ON CONFLICT (snapshot_id, repo_path) DO NOTHING", args);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public boolean captureIncremental(String snapshotId, java.util.Collection<String> changedPaths) {
        Snapshot s = find(snapshotId).orElseThrow(() -> new NoSuchElementException("snapshot " + snapshotId));
        String parentId = s.parentRevision() == null ? null : findByIdentity(s.repo(), s.parentRevision(), null)
                .filter(p -> p.status() == Status.READY).map(Snapshot::snapshotId).orElse(null);
        return captureIncremental(snapshotId, parentId, changedPaths);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public boolean captureIncremental(String snapshotId, String parentSnapshotId,
                                      java.util.Collection<String> changedPaths) {
        Snapshot s = find(snapshotId).orElseThrow(() -> new NoSuchElementException("snapshot " + snapshotId));
        if (s.status() != Status.BUILDING) {
            throw new IllegalStateException("snapshot " + snapshotId + " is " + s.status() + ", not BUILDING");
        }
        Optional<Snapshot> parent = parentSnapshotId == null || parentSnapshotId.equals(snapshotId) ? Optional.empty()
                : find(parentSnapshotId).filter(p -> p.status() == Status.READY && p.repo().equals(s.repo()));
        Integer members = parent.map(p -> jdbc.queryForObject(
                "SELECT count(*) FROM snapshot_symbols WHERE snapshot_id = ?", Integer.class, p.snapshotId())).orElse(0);
        copyEdges(snapshotId, s.repo());
        if (members == null || members == 0) {
            copyManifest(snapshotId, s.repo());
            copySymbols(snapshotId, s.repo());
            return false;
        }
        String parentId = parent.get().snapshotId();
        String[] paths = changedPaths.toArray(String[]::new);
        captured(snapshotId, FILES | SYMBOLS);
        jdbc.update("DELETE FROM files WHERE snapshot_id = ?", snapshotId);
        // unchanged files keep the parent's manifest row and symbol set (O(files), no per-symbol copy)
        jdbc.update("INSERT INTO files (snapshot_id, repo_path, language, content_hash, parse_status, symbol_set, kind) "
                + "SELECT ?, repo_path, language, content_hash, parse_status, symbol_set, kind FROM files "
                + "WHERE snapshot_id = ? AND repo_path <> ALL (?)", snapshotId, parentId, paths);
        insertManifest(snapshotId, s.repo(), paths);
        insertSymbols(snapshotId, s.repo(), paths);
        return true;
    }

    @Override
    public void captureEdges(String snapshotId) {
        Snapshot s = find(snapshotId).orElseThrow(() -> new NoSuchElementException("snapshot " + snapshotId));
        if (s.status() != Status.BUILDING) {
            throw new IllegalStateException("snapshot " + snapshotId + " is " + s.status() + ", not BUILDING");
        }
        copyEdges(snapshotId, s.repo());
    }

    // byte order (COLLATE "C") is deterministic across locales and ~2x cheaper to sort than the default collation
    private static final String EDGE_ORDER = "src_id COLLATE \"C\", dst_name COLLATE \"C\", dst_id COLLATE \"C\", "
            + "kind COLLATE \"C\", dst_arity, dst_recv COLLATE \"C\", dst_param_types COLLATE \"C\", ambiguous";

    private final boolean sqlite;

    private void copyEdges(String snapshotId, String repo) {
        captured(snapshotId, EDGES | EDGE_DIMENSIONS);
        jdbc.update("DELETE FROM snapshot_edge_files WHERE snapshot_id = ?", snapshotId);
        if (sqlite) {
            copyEdgesInTwoStatements(snapshotId, repo);
            return;
        }
        jdbc.update("""
                WITH h AS (
                    SELECT y.file_path AS fp,
                           md5(string_agg(concat_ws(E'\\x1f', e.src_id, e.dst_name, e.kind, COALESCE(e.dst_id, '<null>'),
                               COALESCE(e.dst_arity::text, '<null>'), COALESCE(e.dst_recv, '<null>'),
                               COALESCE(e.dst_param_types, '<null>'), e.ambiguous::text, e.edge_type,
                               COALESCE(e.resolution_status, '<null>'), COALESCE(e.impact_certainty, '<null>'),
                               e.provider, COALESCE(e.provider_version, '<null>'),
                               COALESCE(e.confidence::text, '<null>')), E'\\x1e'
                               ORDER BY""" + " " + qualified("e.") + """
                           )) AS sh
                    FROM edges e JOIN symbols y ON y.id = e.src_id WHERE e.repo = ? GROUP BY y.file_path),
                n AS (SELECT fp, sh FROM h WHERE NOT EXISTS (
                          SELECT 1 FROM edge_sets x WHERE x.set_hash = h.sh AND x.ord = 1)),
                ins AS (
                    INSERT INTO edge_sets (set_hash, ord, src_id, dst_name, kind, dst_id, dst_arity, dst_recv,
                                           dst_param_types, ambiguous, edge_type, resolution_status,
                                           impact_certainty, provider, provider_version, confidence)
                    SELECT n.sh, row_number() OVER (PARTITION BY n.fp ORDER BY""" + " " + qualified("e.") + """
                           ), e.src_id, e.dst_name, e.kind, e.dst_id, e.dst_arity, e.dst_recv, e.dst_param_types,
                           e.ambiguous, e.edge_type, e.resolution_status, e.impact_certainty, e.provider,
                           e.provider_version, e.confidence
                    FROM edges e JOIN symbols y ON y.id = e.src_id JOIN n ON n.fp = y.file_path WHERE e.repo = ?
                    ON CONFLICT (set_hash, ord) DO NOTHING)
                INSERT INTO snapshot_edge_files (snapshot_id, file_path, set_hash) SELECT ?, fp, sh FROM h
                """, repo, repo, snapshotId);
    }

    private String edgeSetHashes() {
        return """
                SELECT y.file_path AS fp,
                       md5(string_agg(concat_ws(E'\\x1f', e.src_id, e.dst_name, e.kind, COALESCE(e.dst_id, '<null>'),
                           COALESCE(e.dst_arity::text, '<null>'), COALESCE(e.dst_recv, '<null>'),
                           COALESCE(e.dst_param_types, '<null>'), e.ambiguous::text, e.edge_type,
                           COALESCE(e.resolution_status, '<null>'), COALESCE(e.impact_certainty, '<null>'),
                           e.provider, COALESCE(e.provider_version, '<null>'),
                           COALESCE(e.confidence::text, '<null>')), E'\\x1e'
                           ORDER BY""" + " " + qualified("e.") + """
                       )) AS sh
                FROM edges e JOIN symbols y ON y.id = e.src_id WHERE e.repo = ? GROUP BY y.file_path""";
    }

    /** SQLite has no data-modifying CTEs: the same capture as two statements. */
    private void copyEdgesInTwoStatements(String snapshotId, String repo) {
        jdbc.update("INSERT INTO edge_sets (set_hash, ord, src_id, dst_name, kind, dst_id, dst_arity, dst_recv, "
                + "dst_param_types, ambiguous, edge_type, resolution_status, impact_certainty, provider, "
                + "provider_version, confidence) "
                + "SELECT n.sh, row_number() OVER (PARTITION BY n.fp ORDER BY " + qualified("e.") + "), e.src_id, "
                + "e.dst_name, e.kind, e.dst_id, e.dst_arity, e.dst_recv, e.dst_param_types, e.ambiguous, e.edge_type, "
                + "e.resolution_status, e.impact_certainty, e.provider, e.provider_version, e.confidence "
                + "FROM edges e JOIN symbols y ON y.id = e.src_id "
                + "JOIN (SELECT fp, sh FROM (" + edgeSetHashes() + ") h WHERE NOT EXISTS ("
                + "SELECT 1 FROM edge_sets x WHERE x.set_hash = h.sh AND x.ord = 1)) n ON n.fp = y.file_path "
                + "WHERE e.repo = ? ON CONFLICT (set_hash, ord) DO NOTHING", repo, repo);
        jdbc.update("INSERT INTO snapshot_edge_files (snapshot_id, file_path, set_hash) SELECT ?, fp, sh FROM ("
                + edgeSetHashes() + ") h WHERE true", snapshotId, repo);
    }

    private static String qualified(String alias) {
        return EDGE_ORDER.replaceAll("(^|, )(\\w+)", "$1" + alias + "$2");
    }

    @Override
    public List<SnapshotEdge> edges(String snapshotId) {
        return jdbc.query("SELECT x.src_id, x.dst_name, x.kind, x.dst_id, x.dst_arity, x.dst_recv, x.dst_param_types, "
                        + "x.ambiguous FROM snapshot_edge_files f JOIN edge_sets x ON x.set_hash = f.set_hash "
                        + "WHERE f.snapshot_id = ? ORDER BY " + qualified("x."),
                (rs, i) -> new SnapshotEdge(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        (Integer) rs.getObject(5), rs.getString(6), rs.getString(7), rs.getBoolean(8)), snapshotId);
    }

    @Override
    public void captureSymbols(String snapshotId) {
        Snapshot s = find(snapshotId).orElseThrow(() -> new NoSuchElementException("snapshot " + snapshotId));
        if (s.status() != Status.BUILDING) {
            throw new IllegalStateException("snapshot " + snapshotId + " is " + s.status() + ", not BUILDING");
        }
        copySymbols(snapshotId, s.repo());
    }

    private void copySymbols(String snapshotId, String repo) {
        captured(snapshotId, SYMBOLS);
        jdbc.update("UPDATE files SET symbol_set = NULL WHERE snapshot_id = ?", snapshotId);
        insertSymbols(snapshotId, repo, null);
    }

    private void insertSymbols(String snapshotId, String repo, String[] onlyPaths) {
        String filter = onlyPaths == null ? "" : " AND s.file_path = ANY (?)";
        Object[] args = onlyPaths == null ? new Object[] {repo, snapshotId} : new Object[] {repo, onlyPaths, snapshotId};
        if (sqlite) {
            insertSymbolsInTwoStatements(snapshotId, repo, onlyPaths, filter);
            return;
        }
        jdbc.update("""
                WITH cur AS (
                    SELECT s.id, s.repo, s.file_path, s.language, s.kind, s.name, s.symbol_path, s.signature,
                           s.doc_first_line, s.start_line, s.end_line, s.content_hash, s.arity,
                           COALESCE(k.skeleton_text, '') AS skeleton_text, COALESCE(k.token_count, 0) AS token_count,
                           md5(concat_ws(E'\\x1f', s.file_path, s.language, s.kind, s.name, s.symbol_path, s.signature,
                               s.doc_first_line, s.start_line, s.end_line, s.content_hash, COALESCE(s.arity, -1),
                               COALESCE(k.skeleton_text, ''), COALESCE(k.token_count, 0))) AS vh
                    FROM symbols s LEFT JOIN skeletons k ON k.symbol_id = s.id WHERE s.repo = ?""" + filter + """
                    ),
                ins AS (
                    INSERT INTO symbol_versions (symbol_id, version_hash, repo, file_path, language, kind, name,
                           symbol_path, signature, doc_first_line, start_line, end_line, content_hash, arity,
                           skeleton_text, token_count)
                    SELECT id, vh, repo, file_path, language, kind, name, symbol_path, signature, doc_first_line,
                           start_line, end_line, content_hash, arity, skeleton_text, token_count FROM cur
                    ON CONFLICT (symbol_id, version_hash) DO NOTHING),
                sets AS (SELECT file_path, max(language) AS language,
                                md5(string_agg(id || E'\\x1f' || vh, E'\\x1e' ORDER BY id COLLATE "C")) AS sh
                         FROM cur GROUP BY file_path),
                ins2 AS (
                    INSERT INTO symbol_sets (set_hash, symbol_id, version_hash)
                    SELECT sets.sh, cur.id, cur.vh FROM cur JOIN sets ON sets.file_path = cur.file_path
                    ON CONFLICT (set_hash, symbol_id) DO NOTHING)
                INSERT INTO files (snapshot_id, repo_path, language, content_hash, parse_status, kind, symbol_set)
                SELECT ?, file_path, language, '', 'parsed', 'source', sh FROM sets
                ON CONFLICT (snapshot_id, repo_path) DO UPDATE SET symbol_set = excluded.symbol_set
                """, args);
    }

    private void insertSymbolsInTwoStatements(String snapshotId, String repo, String[] onlyPaths, String filter) {
        String cur = """
                SELECT s.id, s.repo, s.file_path, s.language, s.kind, s.name, s.symbol_path, s.signature,
                       s.doc_first_line, s.start_line, s.end_line, s.content_hash, s.arity,
                       COALESCE(k.skeleton_text, '') AS skeleton_text, COALESCE(k.token_count, 0) AS token_count,
                       md5(concat_ws(E'\\x1f', s.file_path, s.language, s.kind, s.name, s.symbol_path, s.signature,
                           s.doc_first_line, s.start_line, s.end_line, s.content_hash, COALESCE(s.arity, -1),
                           COALESCE(k.skeleton_text, ''), COALESCE(k.token_count, 0))) AS vh
                FROM symbols s LEFT JOIN skeletons k ON k.symbol_id = s.id WHERE s.repo = ?""" + filter;
        Object[] curArgs = onlyPaths == null ? new Object[] {repo} : new Object[] {repo, onlyPaths};
        jdbc.update("INSERT INTO symbol_versions (symbol_id, version_hash, repo, file_path, language, kind, name, "
                + "symbol_path, signature, doc_first_line, start_line, end_line, content_hash, arity, skeleton_text, "
                + "token_count) SELECT id, vh, repo, file_path, language, kind, name, symbol_path, signature, "
                + "doc_first_line, start_line, end_line, content_hash, arity, skeleton_text, token_count FROM (" + cur
                + ") c WHERE true ON CONFLICT (symbol_id, version_hash) DO NOTHING", curArgs);
        String sets = "SELECT file_path, max(language) AS language, md5(string_agg(id || E'\\x1f' || vh, E'\\x1e' ORDER BY id COLLATE \"C\")) AS sh "
                + "FROM (" + cur + ") c GROUP BY file_path";
        Object[] twice = new Object[curArgs.length * 2];
        System.arraycopy(curArgs, 0, twice, 0, curArgs.length);
        System.arraycopy(curArgs, 0, twice, curArgs.length, curArgs.length);
        jdbc.update("INSERT INTO symbol_sets (set_hash, symbol_id, version_hash) SELECT h.sh, c.id, c.vh FROM (" + cur
                + ") c JOIN (" + sets + ") h ON h.file_path = c.file_path WHERE true "
                + "ON CONFLICT (set_hash, symbol_id) DO NOTHING", twice);
        Object[] ins = new Object[curArgs.length + 1];
        ins[0] = snapshotId;
        System.arraycopy(curArgs, 0, ins, 1, curArgs.length);
        jdbc.update("INSERT INTO files (snapshot_id, repo_path, language, content_hash, parse_status, kind, symbol_set) "
                + "SELECT ?, file_path, language, '', 'parsed', 'source', sh FROM (" + sets + ") h WHERE true "
                + "ON CONFLICT (snapshot_id, repo_path) DO UPDATE SET symbol_set = excluded.symbol_set", ins);
    }

    private static final String SYMBOL_COLS = "v.symbol_id, v.repo, v.file_path, v.language, v.kind, v.name, "
            + "v.symbol_path, v.signature, v.doc_first_line, v.start_line, v.end_line, v.content_hash, "
            + "v.skeleton_text, v.token_count";
    private static final RowMapper<SnapshotSymbol> SYMBOL_MAPPER = (rs, i) -> new SnapshotSymbol(
            rs.getString("symbol_id"), rs.getString("repo"), rs.getString("file_path"), rs.getString("language"),
            rs.getString("kind"), rs.getString("name"), rs.getString("symbol_path"), rs.getString("signature"),
            rs.getString("doc_first_line"), rs.getInt("start_line"), rs.getInt("end_line"),
            rs.getString("content_hash"), rs.getString("skeleton_text"), rs.getInt("token_count"));

    @Override
    public List<SnapshotSymbol> symbols(String snapshotId) {
        return jdbc.query("SELECT " + SYMBOL_COLS + " FROM snapshot_symbols m JOIN symbol_versions v "
                + "ON v.symbol_id = m.symbol_id AND v.version_hash = m.version_hash WHERE m.snapshot_id = ? "
                + "ORDER BY v.symbol_id", SYMBOL_MAPPER, snapshotId);
    }

    @Override
    public Optional<SnapshotSymbol> symbol(String snapshotId, String symbolId) {
        return jdbc.query("SELECT " + SYMBOL_COLS + " FROM snapshot_symbols m JOIN symbol_versions v "
                + "ON v.symbol_id = m.symbol_id AND v.version_hash = m.version_hash WHERE m.snapshot_id = ? "
                + "AND m.symbol_id = ?", SYMBOL_MAPPER, snapshotId, symbolId).stream().findFirst();
    }

    @Override
    public List<FileRow> files(String snapshotId) {
        return jdbc.query("SELECT snapshot_id, repo_path, language, content_hash, parse_status, kind FROM files "
                + "WHERE snapshot_id = ? ORDER BY repo_path", FILE_MAPPER, snapshotId);
    }

    @Override
    public Optional<FileRow> file(String snapshotId, String repoPath) {
        return jdbc.query("SELECT snapshot_id, repo_path, language, content_hash, parse_status, kind FROM files "
                + "WHERE snapshot_id = ? AND repo_path = ?", FILE_MAPPER, snapshotId, repoPath).stream().findFirst();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public boolean backfill(String repo, String baseRevision) {
        Integer existing = jdbc.queryForObject("SELECT count(*) FROM snapshots WHERE repo = ?", Integer.class, repo);
        if (existing != null && existing > 0) {
            return false;
        }
        String id = "bf-" + java.util.UUID.randomUUID();
        jdbc.update("INSERT INTO snapshots (snapshot_id, repo, base_revision, worktree_fingerprint, status, graph_version) "
                + "VALUES (?,?,?,'','READY',(SELECT graph_version FROM repo_state WHERE repo = ?))", id, repo, baseRevision,
                repo);
        copyManifest(id, repo);
        copySymbols(id, repo);
        copyEdges(id, repo);
        return true;
    }

    @Override
    public int dropIncompleteReady(String repo) {
        return jdbc.update("DELETE FROM snapshots WHERE repo = ? AND status = 'READY' AND captured <> ?", repo, COMPLETE);
    }


    @Override
    @org.springframework.transaction.annotation.Transactional
    public int prune(String repo, int keep) {
        if (keep < 1) {
            return 0;
        }
        List<String> doomed = jdbc.queryForList("""
                SELECT snapshot_id FROM snapshots WHERE repo = ? AND status <> 'BUILDING'
                  AND snapshot_id NOT IN (SELECT snapshot_id FROM snapshots WHERE repo = ?
                                          ORDER BY updated_at DESC, snapshot_id DESC LIMIT ?)
                  AND snapshot_id <> COALESCE((SELECT snapshot_id FROM snapshots WHERE repo = ? AND status = 'READY'
                                          ORDER BY updated_at DESC, snapshot_id DESC LIMIT 1), '')
                """, String.class, repo, repo, keep, repo);
        if (doomed.isEmpty()) {
            return 0;
        }
        String[] ids = doomed.toArray(String[]::new);
        List<String> sets = jdbc.queryForList("SELECT DISTINCT set_hash FROM snapshot_edge_files "
                + "WHERE snapshot_id = ANY (?)", String.class, (Object) ids);
        List<String> symbolSets = jdbc.queryForList("SELECT DISTINCT symbol_set FROM files "
                + "WHERE snapshot_id = ANY (?) AND symbol_set IS NOT NULL", String.class, (Object) ids);
        int deleted = jdbc.update("DELETE FROM snapshots WHERE snapshot_id = ANY (?)", (Object) ids);
        if (!symbolSets.isEmpty()) {
            jdbc.update("""
                    DELETE FROM symbol_sets WHERE set_hash = ANY (?)
                      AND NOT EXISTS (SELECT 1 FROM files f WHERE f.symbol_set = symbol_sets.set_hash)
                    """, (Object) symbolSets.toArray(String[]::new));
        }
        jdbc.update("""
                DELETE FROM symbol_versions WHERE repo = ? AND NOT EXISTS (
                    SELECT 1 FROM symbol_sets m WHERE m.symbol_id = symbol_versions.symbol_id
                                                AND m.version_hash = symbol_versions.version_hash)
                """, repo);
        if (!sets.isEmpty()) {
            jdbc.update("""
                    DELETE FROM edge_sets WHERE set_hash = ANY (?)
                      AND NOT EXISTS (SELECT 1 FROM snapshot_edge_files f WHERE f.set_hash = edge_sets.set_hash)
                    """, (Object) sets.toArray(String[]::new));
        }
        return deleted;
    }


    @Override
    public void markReady(String snapshotId) {
        transition(snapshotId, Status.READY);
        // F-047: a repo's first snapshot is absent from planner stats (est. 1 row); later ones look alike, so one
        // ANALYZE per ANALYZE_EVERY publishes keeps the estimates (S5.31 UC-G31.2)
        boolean firstOfRepo = Integer.valueOf(1).equals(jdbc.queryForObject("SELECT count(*) FROM snapshots "
                + "WHERE status = 'READY' AND repo = (SELECT repo FROM snapshots WHERE snapshot_id = ?)", Integer.class,
                snapshotId));
        if (!firstOfRepo && publishesSinceAnalyze.incrementAndGet() < ANALYZE_EVERY) {
            return;
        }
        publishesSinceAnalyze.set(0);
        try {
            jdbc.execute("ANALYZE snapshot_edge_files, files");
            analyzeRuns.incrementAndGet();
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(PgSnapshotStore.class).debug("snapshot ANALYZE skipped: {}", e.toString());
        }
    }

    @Override
    public void markFailed(String snapshotId) {
        transition(snapshotId, Status.FAILED);
    }

    private void transition(String snapshotId, Status to) {
        int rows = jdbc.update("UPDATE snapshots SET status = ?, updated_at = clock_timestamp() "
                + "WHERE snapshot_id = ? AND status = 'BUILDING'", to.name(), snapshotId);
        if (rows == 0) {
            Snapshot s = find(snapshotId).orElseThrow(() -> new NoSuchElementException("snapshot " + snapshotId));
            throw new IllegalStateException("snapshot " + snapshotId + " is " + s.status() + ", not BUILDING");
        }
    }

    @Override
    public Optional<Snapshot> find(String snapshotId) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE snapshot_id = ?", MAPPER, snapshotId)
                .stream().findFirst();
    }

    @Override
    public Optional<Snapshot> findByIdentity(String repo, String baseRevision, String worktreeFingerprint) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE repo = ? AND base_revision = ? "
                        + "AND worktree_fingerprint = ?", MAPPER, repo, baseRevision,
                fingerprintColumn(worktreeFingerprint)).stream().findFirst();
    }

    @Override
    public Long graphVersionOf(String snapshotId) {
        List<Long> v = jdbc.query("SELECT graph_version FROM snapshots WHERE snapshot_id = ?",
                (rs, i) -> rs.getObject(1) == null ? null : rs.getLong(1), snapshotId);   // SQLite yields Integer
        return v.isEmpty() ? null : v.get(0);
    }

    @Override
    public void setGraphVersion(String snapshotId, long graphVersion) {
        jdbc.update("UPDATE snapshots SET graph_version = ? WHERE snapshot_id = ?", graphVersion, snapshotId);
    }

    @Override
    public void discard(String snapshotId) {
        jdbc.update("DELETE FROM snapshots WHERE snapshot_id = ? AND status = 'BUILDING'", snapshotId);
    }

    @Override
    public void retire(String snapshotId) {
        jdbc.update("DELETE FROM snapshots WHERE snapshot_id = ? AND status <> 'BUILDING'", snapshotId);
    }

    @Override
    public List<Snapshot> buildingSince(java.time.Instant before) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE status = 'BUILDING' AND updated_at < ? "
                + "ORDER BY updated_at", MAPPER, java.sql.Timestamp.from(before));
    }

    @Override
    public Optional<Snapshot> latest(String repo) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE repo = ? "
                + "ORDER BY updated_at DESC, snapshot_id DESC LIMIT 1", MAPPER, repo).stream().findFirst();
    }

    @Override
    public List<String> callersOf(String snapshotId, String symbolId) {
        return jdbc.queryForList("SELECT DISTINCT x.src_id FROM snapshot_edge_files f "
                + "JOIN edge_sets x ON x.set_hash = f.set_hash WHERE f.snapshot_id = ? AND x.dst_id = ? "
                + "AND x.kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint') "
                + "ORDER BY x.src_id", String.class, snapshotId, symbolId);
    }

    @Override
    public io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming incoming(String snapshotId,
                                                                                    List<String> symbolIds) {
        if (symbolIds.isEmpty()) {
            return io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming.fromRows(List.of());
        }
        return io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming.fromRows(jdbc.query(
                "SELECT x.dst_id, x.src_id, f.file_path, x.ambiguous, x.impact_certainty, x.kind "
                        + "FROM snapshot_edge_files f JOIN edge_sets x ON x.set_hash = f.set_hash "
                        + "WHERE f.snapshot_id = ? AND x.dst_id = ANY (?) AND x.kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint') ORDER BY x.dst_id, x.src_id",
                (rs, i) -> new Object[]{rs.getString(1), rs.getString(2),
                        io.github.vedmider.dylext.domain.model.TestPaths.isTest(rs.getString(3)), rs.getBoolean(4),
                        rs.getString(5), rs.getString(6)}, snapshotId, symbolIds.toArray(String[]::new)));
    }

    @Override
    public List<String> supertypesOf(String snapshotId, String typeId) {
        return jdbc.queryForList("SELECT DISTINCT x.dst_id FROM snapshot_edge_files f "
                + "JOIN edge_sets x ON x.set_hash = f.set_hash WHERE f.snapshot_id = ? AND f.file_path = ? "
                + "AND x.src_id = ? AND x.kind = 'supertype' AND x.dst_id IS NOT NULL ORDER BY x.dst_id", String.class,
                snapshotId, typeId.split(":", 3)[1], typeId);   // file filter: edge_sets has no src_id index
    }

    @Override
    public List<String> subtypesOf(String snapshotId, String typeId) {
        return jdbc.queryForList("SELECT DISTINCT x.src_id FROM snapshot_edge_files f "
                + "JOIN edge_sets x ON x.set_hash = f.set_hash WHERE f.snapshot_id = ? AND x.dst_id = ? "
                + "AND x.kind = 'supertype' ORDER BY x.src_id", String.class, snapshotId, typeId);
    }

    @Override
    public List<String> incomingCertainties(String snapshotId, String symbolId) {
        return jdbc.queryForList("SELECT DISTINCT x.impact_certainty FROM snapshot_edge_files f "
                + "JOIN edge_sets x ON x.set_hash = f.set_hash WHERE f.snapshot_id = ? AND x.dst_id = ? "
                + "AND x.kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint') "
                + "AND x.impact_certainty IS NOT NULL", String.class, snapshotId, symbolId);
    }

    @Override
    public List<String> testsFor(String snapshotId, String symbolId) {
        return jdbc.query("SELECT DISTINCT x.src_id, f.file_path FROM snapshot_edge_files f "
                + "JOIN edge_sets x ON x.set_hash = f.set_hash WHERE f.snapshot_id = ? AND x.dst_id = ? "
                + "AND x.kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint') "
                + "ORDER BY x.src_id", (rs, i) -> io.github.vedmider.dylext.domain.model.TestPaths.isTest(rs.getString(2))
                ? rs.getString(1) : null, snapshotId, symbolId).stream().filter(java.util.Objects::nonNull).distinct()
                .toList();
    }

    @Override
    public boolean hasAmbiguousCallers(String snapshotId, String symbolId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM snapshot_edge_files f "
                + "JOIN edge_sets x ON x.set_hash = f.set_hash WHERE f.snapshot_id = ? AND x.dst_id = ? "
                + "AND x.kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint') "
                + "AND x.ambiguous)", Boolean.class, snapshotId, symbolId));
    }

    @Override
    public List<String> symbolIdsInFile(String snapshotId, String filePath) {
        return jdbc.queryForList("SELECT m.symbol_id FROM snapshot_symbols m JOIN symbol_versions v "
                + "ON v.symbol_id = m.symbol_id AND v.version_hash = m.version_hash "
                + "WHERE m.snapshot_id = ? AND m.file_path = ? ORDER BY v.start_line, m.symbol_id",
                String.class, snapshotId, filePath);
    }

    @Override
    public void recordParity(ParityResult r) {
        jdbc.update("INSERT INTO snapshot_parity (analysis_id, repo, symbol_id, snapshot_id, outcome, global_count, "
                        + "snapshot_count, missing_sample, extra_sample) VALUES (?,?,?,?,?,?,?,?,?)",
                r.analysisId(), r.repo(), r.symbolId(), r.snapshotId(), r.outcome(), r.globalCount(),
                r.snapshotCount(), r.missingSample().toArray(String[]::new), r.extraSample().toArray(String[]::new));
    }

    @Override
    public Optional<Snapshot> latestReady(String repo) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE repo = ? AND status = 'READY' "
                + "ORDER BY updated_at DESC, snapshot_id DESC LIMIT 1", MAPPER, repo).stream().findFirst();
    }

    private static String fingerprintColumn(String fingerprint) {
        return fingerprint == null ? "" : fingerprint;
    }

    private static Snapshot map(ResultSet rs, int row) throws SQLException {
        String fp = rs.getString("worktree_fingerprint");
        return new Snapshot(rs.getString("snapshot_id"), rs.getString("repo"), rs.getString("base_revision"),
                rs.getString("parent_revision"), fp == null || fp.isEmpty() ? null : fp,
                Status.valueOf(rs.getString("status")), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
