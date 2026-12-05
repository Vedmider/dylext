package io.github.vedmider.dylext.adapter.out.store;

import org.springframework.util.function.SingletonSupplier;
import org.springframework.beans.factory.ObjectProvider;
import java.util.function.Supplier;
import io.github.vedmider.dylext.domain.port.out.WriteFence;
import org.springframework.beans.factory.annotation.Value;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.model.CodeEdge;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Summary;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Repository
public class PgDigestStore implements DigestStore {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final String resolveMode;

    private final int maxFanout;
    private final int hotNameThreshold;
    private final int maxSyncReopen;

    public PgDigestStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                         @Value("${dylext.edges.resolve:type}") String resolveMode,
                         @Value("${dylext.edges.max-fanout:16}") int maxFanout,
                         @Value("${dylext.edges.hot-name-threshold:2000}") int hotNameThreshold,
                         @Value("${dylext.edges.max-sync-reopen:5000}") int maxSyncReopen,
                         ObjectProvider<WriteFence> fence) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactionManager);
        this.resolveMode = resolveMode;
        this.maxFanout = Math.max(1, maxFanout);
        this.hotNameThreshold = hotNameThreshold;
        this.maxSyncReopen = maxSyncReopen;
        this.fence = SingletonSupplier.of(fence::getIfAvailable);
    }

    private final Supplier<WriteFence> fence;

    /** One commit for a whole file's writes instead of one fsync per statement. */
    @Override
    public void atomically(Runnable work) {
        tx.executeWithoutResult(status -> {
            WriteFence f = fence.get();
            if (f != null) {
                f.check();   // S5.30: a stale owner must not commit after another took the lease
            }
            work.run();
        });
    }

    @Override
    public void clearRepo(String repo) {
        atomically(() -> {
            jdbc.update("DELETE FROM edges WHERE repo=?", repo);
            jdbc.update("DELETE FROM symbols WHERE repo=?", repo);   // cascades skeletons + summaries
            jdbc.update("DELETE FROM repo_skipped_files WHERE repo=?", repo);
            jdbc.update("DELETE FROM edge_reopen_pending_files WHERE repo=?", repo);
            jdbc.update("UPDATE repo_state SET git_cursor=NULL, graph_version = graph_version + 1 WHERE repo=?", repo);
        });
    }

    @Override
    public void upsert(Symbol s, Skeleton sk) {
        jdbc.update("""
                INSERT INTO symbols (id, repo, file_path, language, kind, name, symbol_path,
                                     signature, doc_first_line, start_line, end_line, content_hash, arity, embed_key)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (id) DO UPDATE SET
                    repo=EXCLUDED.repo, file_path=EXCLUDED.file_path, language=EXCLUDED.language,
                    kind=EXCLUDED.kind, name=EXCLUDED.name, symbol_path=EXCLUDED.symbol_path,
                    signature=EXCLUDED.signature, doc_first_line=EXCLUDED.doc_first_line,
                    start_line=EXCLUDED.start_line, end_line=EXCLUDED.end_line,
                    content_hash=EXCLUDED.content_hash, arity=EXCLUDED.arity, embed_key=EXCLUDED.embed_key
                """,
                s.id(), s.repo(), s.filePath(), s.language(), s.kind().name(), s.name(),
                s.symbolPath(), s.signature(), s.docFirstLine(), s.startLine(), s.endLine(),
                s.contentHash(), arityOf(s.symbolPath()), io.github.vedmider.dylext.domain.model.EmbedText.keyOf(s));
        jdbc.update("""
                INSERT INTO skeletons (symbol_id, content_hash, skeleton_text, token_count)
                VALUES (?,?,?,?)
                ON CONFLICT (symbol_id) DO UPDATE SET
                    content_hash=EXCLUDED.content_hash, skeleton_text=EXCLUDED.skeleton_text,
                    token_count=EXCLUDED.token_count
                """,
                sk.symbolId(), sk.contentHash(), sk.text(), sk.tokenCount());
    }

    @Override
    public void upsertFile(List<Symbol> symbols, List<Skeleton> skeletons,
                           java.util.Map<String, List<CodeEdge>> edgesBySource) {
        if (symbols.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("""
                INSERT INTO symbols (id, repo, file_path, language, kind, name, symbol_path,
                                     signature, doc_first_line, start_line, end_line, content_hash, arity, embed_key)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (id) DO UPDATE SET
                    repo=EXCLUDED.repo, file_path=EXCLUDED.file_path, language=EXCLUDED.language,
                    kind=EXCLUDED.kind, name=EXCLUDED.name, symbol_path=EXCLUDED.symbol_path,
                    signature=EXCLUDED.signature, doc_first_line=EXCLUDED.doc_first_line,
                    start_line=EXCLUDED.start_line, end_line=EXCLUDED.end_line,
                    content_hash=EXCLUDED.content_hash, arity=EXCLUDED.arity, embed_key=EXCLUDED.embed_key
                """, symbols.stream().map(s -> new Object[] {s.id(), s.repo(), s.filePath(), s.language(),
                s.kind().name(), s.name(), s.symbolPath(), s.signature(), s.docFirstLine(), s.startLine(), s.endLine(),
                s.contentHash(), arityOf(s.symbolPath()), io.github.vedmider.dylext.domain.model.EmbedText.keyOf(s)})
                .toList());
        jdbc.batchUpdate("""
                INSERT INTO skeletons (symbol_id, content_hash, skeleton_text, token_count)
                VALUES (?,?,?,?)
                ON CONFLICT (symbol_id) DO UPDATE SET
                    content_hash=EXCLUDED.content_hash, skeleton_text=EXCLUDED.skeleton_text,
                    token_count=EXCLUDED.token_count
                """, skeletons.stream().map(k -> new Object[] {k.symbolId(), k.contentHash(), k.text(), k.tokenCount()})
                .toList());
        jdbc.update("DELETE FROM edges WHERE src_id = ANY (?)",
                (Object) symbols.stream().map(Symbol::id).toArray(String[]::new));
        List<Object[]> edges = new java.util.ArrayList<>();
        for (Symbol s : symbols) {
            for (CodeEdge e : edgesBySource.getOrDefault(s.id(), List.of())) {
                edges.add(new Object[] {e.repo(), e.srcId(), e.dstId(), e.dstName(), e.kind(), e.dstArity(), e.dstRecv(),
                        e.dstParamTypes()});
            }
        }
        jdbc.batchUpdate("INSERT INTO edges (repo, src_id, dst_id, dst_name, kind, dst_arity, dst_recv, "
                + "dst_param_types) VALUES (?,?,?,?,?,?,?,?)", edges);
    }

    @Override
    public Optional<Symbol> findSymbol(String symbolId) {
        return jdbc.query("SELECT * FROM symbols WHERE id=?", SYMBOL, symbolId).stream().findFirst();
    }

    @Override
    public List<Symbol> findSymbols(java.util.Collection<String> symbolIds) {
        return symbolIds.isEmpty() ? List.of() : jdbc.query("SELECT * FROM symbols WHERE id = ANY (?)", SYMBOL,
                (Object) symbolIds.toArray(String[]::new));
    }

    @Override
    public java.util.Map<String, Integer> skeletonTokenCounts(java.util.Collection<String> symbolIds) {
        java.util.Map<String, Integer> out = new java.util.HashMap<>();
        if (!symbolIds.isEmpty()) {
            jdbc.query("SELECT symbol_id, token_count FROM skeletons WHERE symbol_id = ANY (?)",
                    rs -> { out.put(rs.getString(1), rs.getInt(2)); }, (Object) symbolIds.toArray(String[]::new));
        }
        return out;
    }

    @Override
    public List<Skeleton> findSkeletons(java.util.Collection<String> symbolIds) {
        return symbolIds.isEmpty() ? List.of() : jdbc.query("SELECT * FROM skeletons WHERE symbol_id = ANY (?)",
                SKELETON, (Object) symbolIds.toArray(String[]::new));
    }

    @Override
    public Optional<Skeleton> findSkeleton(String symbolId) {
        return jdbc.query("SELECT * FROM skeletons WHERE symbol_id=?", SKELETON, symbolId)
                .stream().findFirst();
    }

    @Override
    public List<Symbol> symbolsPage(String repo, java.util.Collection<String> kinds, int offset, int limit) {
        return jdbc.query("SELECT * FROM symbols WHERE repo=? AND kind = ANY (?) ORDER BY id LIMIT ? OFFSET ?", SYMBOL,
                repo, (Object) kinds.toArray(String[]::new), limit, offset);
    }

    @Override
    public int countSymbols(String repo, java.util.Collection<String> kinds) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM symbols WHERE repo=? AND kind = ANY (?)", Integer.class,
                repo, (Object) kinds.toArray(String[]::new));
        return n == null ? 0 : n;
    }

    @Override
    public List<Symbol> symbolsInFile(String repo, String filePath) {
        return jdbc.query("SELECT * FROM symbols WHERE repo=? AND file_path=? ORDER BY start_line, id",
                SYMBOL, repo, filePath);
    }

    @Override
    public Optional<String> fileContentHash(String repo, String filePath) {
        return jdbc.query(
                "SELECT content_hash FROM symbols WHERE repo=? AND file_path=? AND symbol_path='<module>'",
                (rs, i) -> rs.getString(1), repo, filePath).stream().findFirst();
    }

    @Override
    public List<String> filesInRepo(String repo) {
        return jdbc.queryForList(
                "SELECT DISTINCT file_path FROM symbols WHERE repo=? ORDER BY file_path",
                String.class, repo);
    }

    @Override
    public List<Symbol> searchSymbols(String repo, String query, int topK, String pathPrefix) {
        String prefix = normalizePrefix(pathPrefix);
        String like = "%" + likeLiteral(query.toLowerCase()) + "%";   // F-072: % and _ match themselves
        return jdbc.query("""
                SELECT *, (
                    (CASE WHEN lower(name) = ? THEN 100 ELSE 0 END) +
                    (CASE WHEN lower(name) LIKE ? ESCAPE '!' THEN 40 ELSE 0 END) +
                    (CASE WHEN lower(signature) LIKE ? ESCAPE '!' THEN 10 ELSE 0 END) +
                    (CASE WHEN lower(doc_first_line) LIKE ? ESCAPE '!' THEN 5 ELSE 0 END)
                ) AS relevance
                FROM symbols
                WHERE repo = ? AND symbol_path <> '<module>'
                  AND (lower(name) LIKE ? ESCAPE '!' OR lower(signature) LIKE ? ESCAPE '!'
                       OR lower(doc_first_line) LIKE ? ESCAPE '!')
                  AND left(file_path, length(?::text)) = ?::text
                ORDER BY relevance DESC, name COLLATE "C", id COLLATE "C"
                LIMIT ?
                """, SYMBOL,
                query.toLowerCase(), like, like, like,
                repo, like, like, like, prefix, prefix, topK);
    }

    /** A LIKE pattern matching {@code text} literally, with {@code !} as the escape character. */
    static String likeLiteral(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static String normalizePrefix(String p) {
        if (p == null) {
            return "";
        }
        String s = p.trim().replace('\\', '/');
        while (s.startsWith("./") || s.startsWith("/")) {
            s = s.startsWith("./") ? s.substring(2) : s.substring(1);
        }
        return s;
    }

    @Override
    public List<RepoRow> listRepos() {
        return jdbc.query("""
                SELECT r.repo, r.root, r.git_cursor,
                  (SELECT count(DISTINCT file_path) FROM symbols s WHERE s.repo = r.repo) AS files,
                  (SELECT count(*) FROM symbols s WHERE s.repo = r.repo AND s.symbol_path <> '<module>') AS symbols
                FROM repo_state r ORDER BY r.repo
                """, (rs, i) -> new RepoRow(rs.getString("repo"), rs.getString("root"),
                rs.getString("git_cursor"), rs.getInt("files"), rs.getInt("symbols")));
    }

    @Override
    public List<FileStat> fileStats(String repo) {
        return jdbc.query("""
                SELECT file_path, min(language) AS language,
                       count(*) FILTER (WHERE symbol_path <> '<module>') AS symbols
                FROM symbols WHERE repo = ? GROUP BY file_path ORDER BY file_path
                """, (rs, i) -> new FileStat(rs.getString("file_path"), rs.getString("language"),
                rs.getInt("symbols")), repo);
    }

    @Override
    public void saveSummary(Summary sm) {
        jdbc.update("""
                INSERT INTO summaries (symbol_id, content_hash, summary_text, build_tokens)
                VALUES (?,?,?,?)
                ON CONFLICT (symbol_id) DO UPDATE SET
                    content_hash=EXCLUDED.content_hash, summary_text=EXCLUDED.summary_text,
                    build_tokens=EXCLUDED.build_tokens
                """,
                sm.symbolId(), sm.contentHash(), sm.text(), sm.buildTokens());
    }

    @Override
    public Optional<Summary> findSummary(String symbolId) {
        return jdbc.query("SELECT * FROM summaries WHERE symbol_id=?", SUMMARY, symbolId)
                .stream().findFirst();
    }

    @Override
    public void deleteSymbol(String symbolId) {
        jdbc.update("DELETE FROM edges WHERE src_id=?", symbolId);
        jdbc.update("DELETE FROM symbols WHERE id=?", symbolId);
    }

    @Override
    public void deleteFile(String repo, String filePath) {
        jdbc.update("DELETE FROM edges WHERE repo=? AND src_id IN "
                + "(SELECT id FROM symbols WHERE repo=? AND file_path=?)", repo, repo, filePath);
        jdbc.update("DELETE FROM symbols WHERE repo=? AND file_path=?", repo, filePath);
        jdbc.update("DELETE FROM repo_skipped_files WHERE repo=? AND file_path=?", repo, filePath);
        bumpGraphVersion(repo);
    }

    @Override
    public void saveSkippedFiles(String repo, java.util.Collection<String> paths, List<SkippedFile> files) {
        atomically(() -> {
            if (paths == null) {
                jdbc.update("DELETE FROM repo_skipped_files WHERE repo=?", repo);
            } else if (!paths.isEmpty()) {
                jdbc.update("DELETE FROM repo_skipped_files WHERE repo=? AND file_path = ANY (?)", repo,
                        paths.toArray(String[]::new));
            }
            jdbc.batchUpdate("INSERT INTO repo_skipped_files (repo, file_path, language, kind) VALUES (?,?,?,?) "
                    + "ON CONFLICT (repo, file_path) DO UPDATE SET language = excluded.language, kind = excluded.kind",
                    files.stream().map(f -> new Object[] {repo, f.path(), f.language(), f.kind()}).toList());
        });
    }

    @Override
    public Optional<SkippedFile> skippedFile(String repo, String path) {
        return jdbc.query("SELECT file_path, language, kind FROM repo_skipped_files WHERE repo=? AND file_path=?",
                (rs, i) -> new SkippedFile(rs.getString(1), rs.getString(2), rs.getString(3)), repo, path)
                .stream().findFirst();
    }

    @Override
    public void saveRepoRoot(String repo, String root) {
        jdbc.update("""
                INSERT INTO repo_state (repo, root) VALUES (?,?)
                ON CONFLICT (repo) DO UPDATE SET root=EXCLUDED.root, updated_at=now()
                """, repo, root);
    }

    @Override
    public Optional<String> repoRoot(String repo) {
        return jdbc.query("SELECT root FROM repo_state WHERE repo=?",
                (rs, i) -> rs.getString(1), repo).stream().findFirst();
    }

    @Override
    public Optional<String> idForUri(String symbolUri) {
        String id;
        try {
            id = SymbolUri.toId(symbolUri);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return jdbc.query("SELECT id FROM symbols WHERE id = ?", (rs, i) -> rs.getString(1), id).stream().findFirst();
    }

    @Override
    public List<String> incomingCertainties(String symbolId) {
        return jdbc.queryForList("SELECT DISTINCT impact_certainty FROM edges WHERE dst_id = ? AND kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint') "
                + "AND impact_certainty IS NOT NULL", String.class, symbolId);
    }

    @Override
    public java.util.Map<String, String> urisForIds(java.util.Collection<String> symbolIds) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        if (symbolIds.isEmpty()) {
            return out;
        }
        jdbc.query("SELECT id FROM symbols WHERE id = ANY (?)",
                rs -> { out.put(rs.getString(1), SymbolUri.fromId(rs.getString(1))); },
                (Object) symbolIds.toArray(String[]::new));
        return out;
    }

    @Override
    public Optional<String> uriForId(String symbolId) {
        return jdbc.query("SELECT id FROM symbols WHERE id = ?", (rs, i) -> rs.getString(1), symbolId)
                .stream().findFirst().map(io.github.vedmider.dylext.domain.analysis.SymbolUri::fromId);
    }

    @Override
    public List<String> dirtyPaths(String repo) {
        List<String[]> rows = jdbc.query("SELECT dirty_paths FROM repo_state WHERE repo = ?",
                (rs, i) -> (String[]) rs.getArray(1).getArray(), repo);
        return rows.isEmpty() ? List.of() : List.of(rows.get(0));
    }

    @Override
    public Optional<String> worktreeFingerprint(String repo) {
        return jdbc.query("SELECT worktree_fingerprint FROM repo_state WHERE repo = ?",
                (rs, i) -> rs.getString(1), repo).stream().filter(java.util.Objects::nonNull).findFirst();
    }

    @Override
    public void saveWorktreeState(String repo, String fingerprint, List<String> dirtyPaths) {
        jdbc.update("UPDATE repo_state SET worktree_fingerprint = ?, dirty_paths = ? WHERE repo = ?", fingerprint,
                dirtyPaths.toArray(String[]::new), repo);
    }

    @Override
    public void saveRepoCursor(String repo, String sha) {
        jdbc.update("UPDATE repo_state SET git_cursor=?, updated_at=now() WHERE repo=?", sha, repo);
    }

    @Override
    public void saveRepoBranch(String repo, String branch) {
        jdbc.update("UPDATE repo_state SET branch=? WHERE repo=?", branch, repo);
    }

    @Override
    public Optional<String> repoBranch(String repo) {
        return jdbc.query("SELECT branch FROM repo_state WHERE repo=?", (rs, i) -> rs.getString(1), repo).stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    @Override
    public void reopenEdgesTo(String repo, java.util.Collection<String> names) {
        reopenEdgesTo(repo, names, hotNameThreshold, maxSyncReopen);
    }

    @Override
    public void reopenEdgesTo(String repo, java.util.Map<String, java.util.Set<String>> filesByName) {
        reopenEdgesTo(repo, filesByName.keySet(), hotNameThreshold, maxSyncReopen);
        List<Object[]> rows = new java.util.ArrayList<>();
        jdbc.queryForList("SELECT dst_name FROM edge_reopen_pending WHERE repo = ? AND dst_name = ANY (?)", String.class,
                repo, filesByName.keySet().toArray(String[]::new))
                .forEach(n -> filesByName.get(n).forEach(f -> rows.add(new Object[] {repo, n, f})));
        jdbc.batchUpdate("INSERT INTO edge_reopen_pending_files (repo, dst_name, file_path) VALUES (?,?,?) "
                + "ON CONFLICT DO NOTHING", rows);
    }

    /**
     * Reopens names smallest-first; a hot name, or one that would push the synchronous total past {@code maxSync},
     * is deferred: its edges keep their binding and the NAME is queued in {@code edge_reopen_pending} (O(1), specs/S2.10).
     * Returns the number of edges deferred.
     */
    public int reopenEdgesTo(String repo, java.util.Collection<String> names, int hotThreshold, int maxSync) {
        if (names.isEmpty()) {
            return 0;
        }
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        jdbc.query("SELECT dst_name, count(*) FROM edges WHERE repo = ? AND dst_name = ANY (?) GROUP BY dst_name",
                rs -> { counts.put(rs.getString(1), rs.getInt(2)); }, repo, names.toArray(String[]::new));
        List<String> now = new java.util.ArrayList<>();
        List<String> later = new java.util.ArrayList<>();
        int total = 0;
        for (String n : names.stream().distinct().sorted(java.util.Comparator
                .comparingInt((String x) -> counts.getOrDefault(x, 0)).thenComparing(x -> x)).toList()) {
            int c = counts.getOrDefault(n, 0);
            if (c > hotThreshold || total + c > maxSync) {
                later.add(n);
            } else {
                now.add(n);
                total += c;
            }
        }
        reopenNow(repo, now);
        if (!now.isEmpty()) {
            bumpGraphVersion(repo);
        }
        if (later.isEmpty()) {
            return 0;
        }
        for (String n : later) {
            jdbc.update("INSERT INTO edge_reopen_pending (repo, dst_name) VALUES (?,?) ON CONFLICT DO NOTHING", repo, n);
        }
        return later.stream().mapToInt(n -> counts.getOrDefault(n, 0)).sum();
    }

    private void reopenNow(String repo, java.util.Collection<String> names) {
        if (names.isEmpty()) {
            return;
        }
        String[] arr = names.toArray(String[]::new);
        jdbc.update("""
                DELETE FROM edges WHERE id IN (
                  SELECT d.id FROM edges d JOIN edges k
                    ON k.repo = d.repo AND k.src_id = d.src_id AND k.dst_name = d.dst_name
                   AND k.dst_arity IS NOT DISTINCT FROM d.dst_arity AND k.dst_recv IS NOT DISTINCT FROM d.dst_recv
                   AND k.dst_param_types IS NOT DISTINCT FROM d.dst_param_types AND k.id < d.id
                  WHERE d.repo = ? AND d.dst_name = ANY(?) AND d.ambiguous)
                """, ps -> {
            ps.setString(1, repo);
            ps.setArray(2, ps.getConnection().createArrayOf("text", arr));
        });
        jdbc.update("DELETE FROM edge_reopen_pending WHERE repo = ? AND dst_name = ANY(?)", repo, arr);
        jdbc.update("DELETE FROM edge_reopen_pending_files WHERE repo = ? AND dst_name = ANY(?)", repo, arr);
        jdbc.update("UPDATE edges SET dst_id = NULL, ambiguous = false, "
                + "resolution_status = NULL, impact_certainty = NULL WHERE repo = ? AND dst_name = ANY(?)", ps -> {
            ps.setString(1, repo);
            ps.setArray(2, ps.getConnection().createArrayOf("text", arr));
        });
    }

    @Override
    public boolean hasPendingReopen(String repo) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM edge_reopen_pending WHERE repo = ?)", Boolean.class, repo));
    }

    // UC-G31.8: a pending name affects a same-named symbol only if its file changed (or no cause was recorded), or if
    // a caller's binding is not pinned by a receiver type and could move on the reopen
    @Override
    public boolean hasPendingIncoming(String symbolId) {
        return anyPendingIncoming(List.of(symbolId));
    }

    @Override
    public boolean anyPendingIncoming(java.util.Collection<String> symbolIds) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM symbols s JOIN edge_reopen_pending p ON p.repo = s.repo AND p.dst_name = s.name
                  WHERE s.id = ANY (?) AND (
                    NOT EXISTS (SELECT 1 FROM edge_reopen_pending_files f WHERE f.repo = p.repo AND f.dst_name = p.dst_name)
                    OR EXISTS (SELECT 1 FROM edge_reopen_pending_files f WHERE f.repo = p.repo AND f.dst_name = p.dst_name
                               AND f.file_path = s.file_path)
                    OR EXISTS (SELECT 1 FROM edges e WHERE e.repo = s.repo AND e.dst_id = s.id AND e.dst_name = s.name
                               AND (e.ambiguous OR e.dst_recv IS NULL OR e.dst_recv = 'this'))))
                """, Boolean.class, (Object) symbolIds.toArray(String[]::new)));
    }

    @Override
    public List<String> reposWithPendingReopen() {
        return jdbc.queryForList("SELECT DISTINCT repo FROM edge_reopen_pending", String.class);
    }

    /** Re-resolves whole pending names, at most ~{@code batch} edges (always at least one name); returns edges done. */
    @Override
    public int drainPendingReopen(String repo, int batch) {
        List<String> names = new java.util.ArrayList<>();
        int total = 0;
        for (var row : jdbc.queryForList("SELECT p.dst_name, (SELECT count(*) FROM edges e WHERE e.repo = p.repo "
                + "AND e.dst_name = p.dst_name) c FROM edge_reopen_pending p WHERE p.repo = ? ORDER BY c, p.dst_name", repo)) {
            int c = ((Number) row.get("c")).intValue();
            if (!names.isEmpty() && total + c > batch) {
                break;
            }
            names.add((String) row.get("dst_name"));
            total += c;
        }
        if (names.isEmpty()) {
            return 0;
        }
        reopenNow(repo, names);
        SCOPE.set(names.toArray(String[]::new));   // only the reopened names are pending again (F-051)
        try {
            resolvePendingEdges(repo);
        } finally {
            SCOPE.remove();
        }
        return total;
    }


    @Override
    public void saveUnreachableLanguages(String repo, java.util.Set<String> languages) {
        jdbc.update("UPDATE repo_state SET unreachable_languages = ? WHERE repo = ?",
                String.join(",", new java.util.TreeSet<>(languages)), repo);
    }

    @Override
    public java.util.Set<String> unreachableLanguages(String repo) {
        return jdbc.query("SELECT unreachable_languages FROM repo_state WHERE repo = ?", (rs, i) -> rs.getString(1), repo)
                .stream().findFirst().filter(v -> !v.isBlank())
                .map(v -> java.util.Set.of(v.split(","))).orElse(java.util.Set.of());
    }

    @Override
    public int indexGeneration(String repo) {
        return jdbc.query("SELECT index_generation FROM repo_state WHERE repo=?",
                (rs, i) -> rs.getInt(1), repo).stream().findFirst().orElse(0);
    }

    @Override
    public void saveIndexGeneration(String repo, int generation) {
        jdbc.update("UPDATE repo_state SET index_generation=? WHERE repo=?", generation, repo);
    }

    @Override
    public Optional<String> repoCursor(String repo) {
        return jdbc.query("SELECT git_cursor FROM repo_state WHERE repo=?",
                (rs, i) -> rs.getString(1), repo).stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    @Override
    public void replaceEdgesFrom(String srcId, List<CodeEdge> edges) {
        jdbc.update("DELETE FROM edges WHERE src_id=?", srcId);
        for (CodeEdge e : edges) {
            jdbc.update("INSERT INTO edges (repo, src_id, dst_id, dst_name, kind, dst_arity, dst_recv, "
                    + "dst_param_types) VALUES (?,?,?,?,?,?,?,?)",
                    e.repo(), e.srcId(), e.dstId(), e.dstName(), e.kind(), e.dstArity(), e.dstRecv(),
                    e.dstParamTypes());
        }
    }

    @Override
    public void resolvePendingEdgesFor(String repo, java.util.Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return;
        }
        SCOPE.set(names.stream().distinct().toArray(String[]::new));
        try {
            resolvePendingEdges(repo);
        } finally {
            SCOPE.remove();
        }
    }

    @Override
    public void resolvePendingEdges(String repo) {
        int changed = resolveByMode(repo);
        changed += classifyCount(repo);
        if (changed > 0) {
            bumpGraphVersion(repo);
        }
    }

    @Override
    public long graphVersion(String repo) {
        return jdbc.query("SELECT graph_version FROM repo_state WHERE repo = ?", (rs, i) -> rs.getLong(1), repo)
                .stream().findFirst().orElse(0L);
    }

    private void bumpGraphVersion(String repo) {
        jdbc.update("UPDATE repo_state SET graph_version = graph_version + 1 WHERE repo = ?", repo);
    }

    private static final ThreadLocal<String[]> SCOPE = new ThreadLocal<>();

    /** " AND <alias>.dst_name = ANY (?)" while a name-scoped resolve runs, else "". */
    private static String scope(String alias) {
        return SCOPE.get() == null ? "" : " AND " + alias + ".dst_name = ANY (?)";
    }

    private static Object[] scoped(Object... leading) {
        if (SCOPE.get() == null) {
            return leading;
        }
        Object[] out = java.util.Arrays.copyOf(leading, leading.length + 1);
        out[leading.length] = SCOPE.get();
        return out;
    }

    private int resolveByMode(String repo) {
        int types = resolveTypeReferences(repo);
        return types + resolveCallsByMode(repo);
    }

    private int resolveCallsByMode(String repo) {
        if ("name".equalsIgnoreCase(resolveMode)) {
            return jdbc.update("""
                    UPDATE edges AS e SET dst_id = s.id
                    FROM symbols s
                    WHERE e.dst_id IS NULL AND e.repo = ?""" + scope("e") + """
                       AND e.kind = 'calls' AND s.repo = e.repo
                      AND s.name = e.dst_name AND s.symbol_path <> '<module>' AND s.kind <> 'FIELD'
                    """, scoped(repo));
        }
        if ("type".equalsIgnoreCase(resolveMode)) {
            return resolveTypeAware(repo);
        }
        // arity mode: resolve each pending edge to the best match (arity-exact, then receiver-match, then stable id)
        return jdbc.update("""
                UPDATE edges AS e SET dst_id = (
                    SELECT s.id FROM symbols s
                    WHERE s.repo = e.repo AND s.symbol_path <> '<module>' AND s.name = e.dst_name
                      AND s.kind <> 'FIELD'
                      AND (e.dst_arity IS NULL OR s.arity IS NULL OR s.arity = e.dst_arity)
                    ORDER BY (s.arity IS NOT DISTINCT FROM e.dst_arity) DESC,
                             (e.dst_recv IS NOT NULL AND s.symbol_path LIKE e.dst_recv || '#%') DESC,
                             s.id
                    LIMIT 1)
                WHERE e.dst_id IS NULL AND e.repo = ?""" + scope("e") + """
                   AND e.kind = 'calls'
                  AND EXISTS (SELECT 1 FROM symbols s2
                              WHERE s2.repo = e.repo AND s2.name = e.dst_name AND s2.symbol_path <> '<module>'
                                AND s2.kind <> 'FIELD')
                """, scoped(repo));
    }

    /**
     * Type-aware resolution (tier A + C): arity narrows candidates; inferred call-site param types pick the
     * exact overload when they match exactly one (A); an un-splittable same-arity tie fans out to all tied
     * candidates, each marked {@code ambiguous} (C) — so a real caller is never dropped as "missing".
     */
    /**
     * Assigns the four relationship dimensions (specs/S2.8) to edges that are new or whose binding changed since they
     * were classified (bound <-> unbound), so the cost follows the changed edges, not the repo size.
     */
    @Override
    public void classifyEdges(String repo) {
        if (classifyCount(repo) > 0) {
            bumpGraphVersion(repo);
        }
    }

    private int classifyCount(String repo) {
        return jdbc.update("""
                UPDATE edges AS e SET provider = 'dylext_ast', provider_version = ?,
                    edge_type = CASE WHEN e.kind = 'references_type' THEN 'REFERENCES_TYPE'
                        WHEN e.kind = 'supertype' THEN k.supertype WHEN e.kind = 'imports' THEN 'IMPORTS'
                        WHEN e.kind = 'tests' THEN 'TESTS' WHEN e.kind = 'overrides' THEN 'OVERRIDES'
                        WHEN e.kind = 'exposes_endpoint' THEN 'EXPOSES_ENDPOINT' ELSE 'CALLS' END,
                    resolution_status = k.status,
                    impact_certainty = CASE WHEN k.status LIKE 'unresolved%' THEN 'speculative'
                        WHEN k.status = 'resolved_interface' OR e.ambiguous OR e.kind <> 'calls'
                            THEN 'potential' ELSE 'direct' END,
                    confidence = CASE WHEN k.status LIKE 'unresolved%' THEN 0.2
                        WHEN k.status = 'resolved_interface' OR e.kind <> 'calls' THEN 0.6
                        WHEN e.ambiguous THEN 0.5 ELSE 1.0 END
                FROM (SELECT e2.id,
                      CASE WHEN d.kind = 'INTERFACE' AND sk.kind <> 'INTERFACE' THEN 'IMPLEMENTS' ELSE 'EXTENDS' END
                          AS supertype, CASE
                        WHEN e2.kind = 'exposes_endpoint' THEN 'declared'
                        WHEN e2.kind <> 'calls' AND e2.dst_id IS NULL THEN 'unresolved_external'
                        WHEN e2.kind <> 'calls' AND d.kind = 'INTERFACE' THEN 'resolved_interface'
                        WHEN e2.kind <> 'calls' THEN 'resolved_concrete'
                        WHEN e2.dst_id IS NOT NULL AND (d.kind = 'INTERFACE' OR o.kind = 'INTERFACE'
                             OR EXISTS (SELECT 1 FROM symbols r WHERE r.repo = e2.repo AND r.kind = 'INTERFACE'
                                        AND r.name = replace(regexp_replace(e2.dst_recv, '^.*[.]', ''), '~', '')))
                            THEN 'resolved_interface'
                        WHEN e2.dst_id IS NOT NULL THEN 'resolved_concrete'
                        WHEN e2.dst_recv IS NOT NULL AND e2.dst_recv <> 'this' AND NOT EXISTS (
                             SELECT 1 FROM symbols r WHERE r.repo = e2.repo
                               AND r.kind IN ('CLASS','INTERFACE','ENUM','RECORD')
                               AND r.name = replace(regexp_replace(e2.dst_recv, '^.*[.]', ''), '~', '')
                               AND (e2.dst_recv NOT LIKE '%.%~' OR r.symbol_path = rtrim(e2.dst_recv, '~')))
                            THEN 'unresolved_external'
                        ELSE 'unresolved_dynamic' END AS status
                      FROM edges e2
                      LEFT JOIN symbols d ON d.id = e2.dst_id
                      LEFT JOIN symbols sk ON sk.id = e2.src_id
                      LEFT JOIN symbols o ON o.id = regexp_replace(e2.dst_id, '#[^#]*$', '')
                      WHERE e2.repo = ? AND (e2.resolution_status IS NULL OR (e2.kind <> 'exposes_endpoint'
                            AND (e2.dst_id IS NULL) <> (e2.resolution_status LIKE 'unresolved%')))) k
                WHERE k.id = e.id
                """, "gen-" + io.github.vedmider.dylext.domain.model.IndexGeneration.CURRENT, repo);
    }

    private int resolveTypeAware(String repo) {
        List<PendingEdge> pending = jdbc.query(
                "SELECT e.id, e.dst_name, e.dst_arity, e.dst_param_types, e.dst_recv, s.language, s.symbol_path "
                        + "FROM edges e "
                        + "JOIN symbols s ON s.id = e.src_id WHERE e.dst_id IS NULL AND e.repo = ? " + scope("e") + " "
                        + "AND e.kind = 'calls' "
                        + "AND EXISTS (SELECT 1 FROM symbols t WHERE t.repo = e.repo AND t.name = e.dst_name)",
                (rs, i) -> new PendingEdge(rs.getLong("id"), rs.getString("dst_name"),
                        (Integer) rs.getObject("dst_arity"), rs.getString("dst_param_types"),
                        rs.getString("dst_recv"), rs.getString("language"), rs.getString("symbol_path")),
                scoped(repo));
        java.util.Map<String, List<Candidate>> byName = new java.util.HashMap<>();
        java.util.Map<String, Set<String>> superCache = new java.util.HashMap<>();
        java.util.Map<String, Set<String>> subCache = new java.util.HashMap<>();
        java.util.Map<String, Set<String>> dispatchCache = new java.util.HashMap<>();
        List<Object[]> resolved = new java.util.ArrayList<>();
        int fannedOut = 0;
        for (PendingEdge e : pending) {
            List<Candidate> candidates = byName.computeIfAbsent(e.language() + "\u0000" + e.dstName(), k -> jdbc.query(
                    "SELECT id, symbol_path, arity, kind, signature FROM symbols WHERE repo = ? AND name = ? "
                            + "AND symbol_path <> '<module>' AND kind <> 'FIELD' AND language = ?",
                    (rs, i) -> new Candidate(rs.getString("id"), rs.getString("symbol_path"),
                            (Integer) rs.getObject("arity"), rs.getString("kind"), rs.getString("signature")),
                    repo, e.dstName(), e.language()));
            if (declaredType(e.recv())) {
                String type = e.recv().substring(0, e.recv().length() - 1);
                Set<String> dispatch = dispatchCache.computeIfAbsent(type, t -> {
                    Set<String> d = new java.util.LinkedHashSet<>(typeSymbolPaths(repo, t));
                    d.addAll(subtypePaths(repo, t, subCache));
                    return d;
                });
                List<Candidate> owned = candidates.stream().filter(c -> dispatch.contains(c.owner())).toList();
                if (owned.isEmpty()) {
                    Set<String> supers = supertypeNames(repo, type, superCache);
                    owned = candidates.stream().filter(c -> supers.stream().anyMatch(c::ownedBy)).toList();
                }
                if (owned.isEmpty()) {
                    continue;   // declared outside the repo (or inherited from an external supertype)
                }
                candidates = owned;
            } else if (typeLike(e.recv())) {
                candidates = candidates.stream().filter(c -> c.ownedBy(e.recv())).toList();   // none = external type
            } else if ("this".equals(e.recv())) {
                List<Candidate> own = candidates.stream().filter(c -> c.enclosing(e.srcPath())).toList();
                candidates = own.isEmpty() ? candidates : own;   // none = inherited from a supertype
            }
            if (candidates.stream().anyMatch(Candidate::callable)) {
                candidates = candidates.stream().filter(Candidate::callable).toList();   // ctor beats its class
            }
            if (candidates.isEmpty()) {
                continue;   // truly unresolved: leave pending (as in arity mode)
            }
            List<Candidate> byArity = candidates.stream()
                    .filter(c -> e.arity() == null || c.arity() == null || c.arity().equals(e.arity())
                            || c.varargsAccepts(e.arity()))
                    .toList();
            if (byArity.isEmpty() && "java".equalsIgnoreCase(e.language())) {
                continue;   // Java arity is exact: no candidate fits, so the target is external
            }
            List<Candidate> pool = byArity.isEmpty() ? candidates : byArity;
            if (pool.size() == 1) {
                resolved.add(new Object[]{pool.get(0).id(), e.id()});
                continue;
            }
            List<Candidate> byType = e.paramTypes() == null ? List.of() : pool.stream()
                    .filter(c -> e.paramTypes().equals(paramTypesOf(c.symbolPath())))
                    .toList();
            if (byType.size() == 1) {   // tier A: exact overload by inferred param types
                resolved.add(new Object[]{byType.get(0).id(), e.id()});
                continue;
            }
            if ((e.recv() == null || e.recv().isEmpty()) && pool.size() > maxFanout) {
                continue;   // S5.26: an unknown receiver with this many candidates says nothing: unresolved_dynamic
            }
            fanOutAmbiguous(e.id(), repo, pool);   // tier C: un-splittable tie
            fannedOut++;
        }
        jdbc.batchUpdate("UPDATE edges SET dst_id = ? WHERE id = ? AND dst_id IS NULL", resolved);
        return resolved.size() + fannedOut;
    }

    /** Binds a type reference to the single repo type its qualifier (package or "*") allows; else leaves it. */
    private int resolveTypeReferences(String repo) {
        return resolveTypeReferencesExact(repo) + resolveOnDemand(repo, true) + resolveOnDemand(repo, false)
                + resolveTestedFunctions(repo) + resolveSidecarImports(repo) + resolveOverrides(repo);
    }

    // S5.28 part 3: a Python/TS import names a module path, not a symbol path: bind a unique same-named type or function.
    private int resolveSidecarImports(String repo) {
        return jdbc.update("""
                UPDATE edges AS e SET dst_id = c.id
                FROM (SELECT e2.id AS edge_id, min(t.id) AS id
                      FROM edges e2
                      JOIN symbols src ON src.id = e2.src_id
                      JOIN symbols t ON t.repo = e2.repo AND t.name = e2.dst_name AND t.language = src.language
                           AND t.kind IN ('CLASS','INTERFACE','ENUM','RECORD','METHOD') AND t.symbol_path NOT LIKE '%#%'
                      WHERE e2.repo = ?""" + scope("e2") + """
                       AND e2.kind = 'imports' AND e2.dst_id IS NULL AND src.language IN ('python', 'typescript', 'javascript')
                      GROUP BY e2.id HAVING count(*) = 1) c
                WHERE e.id = c.edge_id
                """, scoped(repo));
    }

    // S5.28 part 3: a test named after a function (test_foo, TestFoo in Go) binds a unique same-named function.
    private int resolveTestedFunctions(String repo) {
        return jdbc.update("""
                UPDATE edges AS e SET dst_id = c.id
                FROM (SELECT e2.id AS edge_id, min(t.id) AS id
                      FROM edges e2
                      JOIN symbols src ON src.id = e2.src_id
                      JOIN symbols t ON t.repo = e2.repo AND t.name = e2.dst_name AND t.language = src.language
                           AND t.kind = 'METHOD' AND t.file_path <> src.file_path
                      WHERE e2.repo = ?""" + scope("e2") + """
                       AND e2.kind = 'tests' AND e2.dst_id IS NULL
                      GROUP BY e2.id HAVING count(*) = 1) c
                WHERE e.id = c.edge_id
                """, scoped(repo));
    }

    // S5.28 part 3: an overriding method binds each same-named (same-arity) method of its owner's supertypes.
    private int resolveOverrides(String repo) {
        List<Object[]> pending = jdbc.query("SELECT e.id, e.dst_name, e.dst_arity, s.symbol_path, s.language FROM edges e "
                        + "JOIN symbols s ON s.id = e.src_id WHERE e.repo = ? " + scope("e")
                        + " AND e.kind = 'overrides' AND e.dst_id IS NULL",
                (rs, i) -> new Object[] {rs.getLong(1), rs.getString(2), rs.getObject(3), rs.getString(4), rs.getString(5)},
                scoped(repo));
        Map<String, Set<String>> superCache = new HashMap<>();
        int bound = 0;
        for (Object[] p : pending) {
            String owner = Candidate.owner((String) p[3]);
            Set<String> supers = supertypeNames(repo, owner, superCache);
            Integer arity = p[2] == null ? null : ((Number) p[2]).intValue();
            List<String> targets = jdbc.query("SELECT id, symbol_path, arity FROM symbols WHERE repo = ? AND name = ? "
                            + "AND kind = 'METHOD' AND language = ? ORDER BY id",
                    (rs, i) -> new Candidate(rs.getString(1), rs.getString(2), (Integer) rs.getObject(3), "METHOD", null),
                    repo, p[1], p[4]).stream()
                    .filter(c -> supers.stream().anyMatch(c::ownedBy))
                    .filter(c -> arity == null || c.arity() == null || c.arity().equals(arity))
                    .map(Candidate::id).toList();
            if (targets.isEmpty()
                    || jdbc.update("UPDATE edges SET dst_id = ? WHERE id = ? AND dst_id IS NULL", targets.get(0), p[0]) == 0) {
                continue;
            }
            bound++;
            for (String extra : targets.subList(1, targets.size())) {
                jdbc.update("""
                        INSERT INTO edges (repo, src_id, dst_id, dst_name, kind, dst_arity, dst_recv, dst_param_types)
                        SELECT repo, src_id, ?, dst_name, kind, dst_arity, dst_recv, dst_param_types FROM edges WHERE id = ?
                        """, extra, p[0]);
            }
        }
        return bound;
    }

    // S5.28: "own|p1|p2" qualifiers (on-demand imports): the own package first, then a unique type of the listed ones.
    private int resolveOnDemand(String repo, boolean ownPackage) {
        String pkgOfT = "regexp_replace(t.symbol_path, '[.][^.]*$', '')";
        String match = ownPackage ? pkgOfT + " = regexp_replace(e2.dst_recv, '[|].*$', '')"
                : "('|' || e2.dst_recv || '|') LIKE ('%|' || " + pkgOfT + " || '|%')";
        return jdbc.update("""
                UPDATE edges AS e SET dst_id = c.id
                FROM (SELECT e2.id AS edge_id, min(t.id) AS id
                      FROM edges e2
                      JOIN symbols src ON src.id = e2.src_id
                      JOIN symbols t ON t.repo = e2.repo AND t.name = e2.dst_name AND t.language = src.language
                           AND t.kind IN ('CLASS','INTERFACE','ENUM','RECORD')""" + " AND " + match + """
                      WHERE e2.repo = ?""" + scope("e2") + """
                       AND e2.kind IN ('references_type', 'supertype', 'imports', 'tests') AND e2.dst_id IS NULL
                       AND e2.dst_recv LIKE '%|%'
                      GROUP BY e2.id HAVING count(*) = 1) c
                WHERE e.id = c.edge_id
                """, scoped(repo));
    }

    private int resolveTypeReferencesExact(String repo) {
        return jdbc.update("""
                UPDATE edges AS e SET dst_id = c.id
                FROM (SELECT e2.id AS edge_id, min(t.id) AS id
                      FROM edges e2
                      JOIN symbols src ON src.id = e2.src_id
                      JOIN symbols t ON t.repo = e2.repo AND t.name = e2.dst_name AND t.language = src.language
                           AND t.kind IN ('CLASS','INTERFACE','ENUM','RECORD')
                           AND (e2.dst_recv = '*' OR (left(t.symbol_path, length(e2.dst_recv) + 1) = e2.dst_recv || '.'
                                AND substring(t.symbol_path FROM length(e2.dst_recv) + 2) ~ '^[A-Z]'))
                      WHERE e2.repo = ?""" + scope("e2") + """
                       AND e2.kind IN ('references_type', 'supertype', 'imports', 'tests') AND e2.dst_id IS NULL
                      GROUP BY e2.id HAVING count(*) = 1) c
                WHERE e.id = c.edge_id
                """, scoped(repo));
    }

    /** Point the edge at the first candidate and clone an ambiguous edge for each remaining one. */
    private void fanOutAmbiguous(long edgeId, String repo, List<Candidate> pool) {
        if (jdbc.update("UPDATE edges SET dst_id = ?, ambiguous = true WHERE id = ? AND dst_id IS NULL",
                pool.get(0).id(), edgeId) == 0) {
            return;   // F-060: a concurrent resolve already bound (and fanned out) this edge
        }
        for (int i = 1; i < pool.size(); i++) {
            jdbc.update("""
                    INSERT INTO edges (repo, src_id, dst_id, dst_name, kind, dst_arity, dst_recv,
                                       dst_param_types, ambiguous)
                    SELECT repo, src_id, ?, dst_name, kind, dst_arity, dst_recv, dst_param_types, true
                    FROM edges WHERE id = ?
                    """, pool.get(i).id(), edgeId);
        }
    }

    /** The CSV of simple param-type names from a method/constructor symbolPath "...#name(T1,T2)"; "" for (). */
    static String paramTypesOf(String symbolPath) {
        int open = symbolPath.lastIndexOf('(');
        int close = symbolPath.lastIndexOf(')');
        if (open < 0 || close < open) {
            return null;
        }
        return symbolPath.substring(open + 1, close).trim();
    }

    private static boolean typeLike(String recv) {
        return recv != null && !recv.isEmpty() && Character.isUpperCase(recv.charAt(0)) && !recv.contains(".")
                && !recv.equals(recv.toUpperCase(java.util.Locale.ROOT));
    }

    /** S5.26: "Type~" = the declared type of the receiver variable (simple or fully qualified). */
    private static boolean declaredType(String recv) {
        return recv != null && recv.length() > 1 && recv.endsWith("~");
    }

    private static final String TYPE_KINDS = "('CLASS','INTERFACE','ENUM','RECORD')";

    /** Symbol paths of the repo types that extend/implement the type, transitively (virtual dispatch targets). */
    private Set<String> subtypePaths(String repo, String type, java.util.Map<String, Set<String>> cache) {
        return cache.computeIfAbsent(type, t -> {
            Set<String> out = new java.util.LinkedHashSet<>();
            java.util.Deque<String> todo = new java.util.ArrayDeque<>(List.of(t.substring(t.lastIndexOf('.') + 1)));
            Set<String> seen = new java.util.HashSet<>();
            while (!todo.isEmpty() && out.size() < 64) {
                String simple = todo.pop();
                if (!seen.add(simple)) {
                    continue;
                }
                for (var row : jdbc.queryForList("SELECT s.symbol_path, s.name FROM edges e JOIN symbols s ON s.id = e.src_id "
                        + "WHERE e.repo = ? AND e.kind = 'supertype' AND e.dst_name = ?", repo, simple)) {
                    if (out.add((String) row.get("symbol_path"))) {
                        todo.add((String) row.get("name"));
                    }
                }
            }
            return out;
        });
    }

    private List<String> typeSymbolPaths(String repo, String type) {
        String simple = type.substring(type.lastIndexOf('.') + 1);
        return jdbc.queryForList("SELECT symbol_path FROM symbols WHERE repo = ? AND name = ? AND kind IN " + TYPE_KINDS,
                        String.class, repo, simple).stream()
                .filter(p -> type.contains(".") ? p.equals(type) : p.equals(type) || p.endsWith("." + type))
                .toList();
    }

    /** Simple names of the type's repo supertypes, transitively (from the declared extends/implements edges). */
    private Set<String> supertypeNames(String repo, String type, java.util.Map<String, Set<String>> cache) {
        return cache.computeIfAbsent(type, t -> {
            Set<String> out = new java.util.LinkedHashSet<>();
            java.util.Deque<String> todo = new java.util.ArrayDeque<>(List.of(t));
            while (!todo.isEmpty() && out.size() < 32) {
                for (String path : typeSymbolPaths(repo, todo.pop())) {
                    for (String sup : jdbc.queryForList("SELECT e.dst_name FROM edges e JOIN symbols s ON s.id = e.src_id "
                            + "WHERE e.repo = ? AND e.kind = 'supertype' AND s.repo = ? AND s.symbol_path = ?", String.class, repo, repo, path)) {
                        if (out.add(sup)) {
                            todo.add(sup);
                        }
                    }
                }
            }
            return out;
        });
    }

    private record PendingEdge(long id, String dstName, Integer arity, String paramTypes, String recv,
                               String language, String srcPath) {
    }

    private record Candidate(String id, String symbolPath, Integer arity, String kind, String signature) {
        boolean callable() {
            return "METHOD".equals(kind) || "CONSTRUCTOR".equals(kind);
        }

        /** A varargs method of declared arity N is callable with N-1 (empty varargs) or more args. */
        boolean varargsAccepts(int callArity) {
            return signature != null && signature.contains("...") && arity != null && callArity >= arity - 1;
        }

        String owner() {
            return owner(symbolPath);
        }

        boolean ownedBy(String type) {
            String owner = owner(symbolPath);
            return owner.equals(type) || owner.endsWith("." + type);
        }

        boolean enclosing(String callerPath) {
            String mine = owner(symbolPath);
            String caller = owner(callerPath);
            return caller.equals(mine) || caller.startsWith(mine + ".");
        }

        private static String owner(String path) {
            int hash = path.indexOf('#');
            return hash >= 0 ? path.substring(0, hash) : path;
        }
    }

    /** Param count encoded in a method/constructor symbolPath "...#name(T1,T2)"; null when no parens. */
    static Integer arityOf(String symbolPath) {
        int open = symbolPath.lastIndexOf('(');
        int close = symbolPath.lastIndexOf(')');
        if (open < 0 || close < open) {
            return null;
        }
        String inner = symbolPath.substring(open + 1, close).trim();
        if (inner.isEmpty()) {
            return 0;
        }
        int depth = 0;
        int count = 1;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '<' || c == '(' || c == '[') {
                depth++;
            } else if (c == '>' || c == ')' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                count++;
            }
        }
        return count;
    }

    @Override
    public List<String> callersOf(String symbolId) {
        return jdbc.queryForList(
                "SELECT DISTINCT src_id FROM edges WHERE dst_id=? AND kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint') ORDER BY src_id",
                String.class, symbolId);
    }

    @Override
    public io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming incoming(List<String> symbolIds) {
        if (symbolIds.isEmpty()) {
            return io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming.fromRows(List.of());
        }
        return io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming.fromRows(jdbc.query("""
                SELECT e.dst_id, e.src_id, s.file_path, e.ambiguous, e.impact_certainty, e.kind
                FROM edges e LEFT JOIN symbols s ON s.id = e.src_id
                WHERE e.dst_id = ANY (?) AND e.kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint')
                ORDER BY e.dst_id, e.src_id
                """, (rs, i) -> new Object[]{rs.getString(1), rs.getString(2),
                io.github.vedmider.dylext.domain.model.TestPaths.isTest(rs.getString(3)), rs.getBoolean(4),
                rs.getString(5), rs.getString(6)}, (Object) symbolIds.toArray(String[]::new)));
    }

    @Override
    public List<String> relationshipSources(String kind, List<String> dstIds) {
        if (dstIds.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("SELECT DISTINCT src_id FROM edges WHERE kind = ? AND dst_id = ANY (?) ORDER BY src_id",
                String.class, kind, (Object) dstIds.toArray(String[]::new));
    }

    @Override
    public List<String> overriders(String repo, String methodName, String ownerType) {
        String simple = ownerType.substring(ownerType.lastIndexOf('.') + 1);
        Map<String, Set<String>> cache = new HashMap<>();
        return jdbc.query("SELECT DISTINCT e.src_id, s.symbol_path FROM edges e JOIN symbols s ON s.id = e.src_id "
                        + "WHERE e.repo = ? AND e.kind = 'overrides' AND e.dst_name = ? ORDER BY e.src_id",
                (rs, i) -> new String[] {rs.getString(1), rs.getString(2)}, repo, methodName).stream()
                .filter(r -> supertypeNames(repo, Candidate.owner(r[1]), cache).contains(simple))
                .map(r -> r[0]).toList();
    }

    @Override
    public Map<String, List<String>> endpointsOf(List<String> srcIds) {
        if (srcIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT DISTINCT src_id, dst_name FROM edges WHERE kind = 'exposes_endpoint' AND src_id = ANY (?) "
                + "ORDER BY src_id, dst_name", rs -> {
                    out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }, (Object) srcIds.toArray(String[]::new));
        return out;
    }

    @Override
    public List<String> supertypesOf(String typeId) {
        return jdbc.queryForList("SELECT DISTINCT dst_id FROM edges WHERE src_id = ? AND kind = 'supertype' "
                + "AND dst_id IS NOT NULL ORDER BY dst_id", String.class, typeId);
    }

    @Override
    public List<String> subtypesOf(String typeId) {
        return jdbc.queryForList("SELECT DISTINCT src_id FROM edges WHERE dst_id = ? AND kind = 'supertype' "
                + "ORDER BY src_id", String.class, typeId);
    }

    @Override
    public List<String> calleesOf(String symbolId) {
        return jdbc.queryForList(
                "SELECT DISTINCT dst_id FROM edges WHERE src_id=? AND dst_id IS NOT NULL AND dst_id<>? "
                        + "AND kind = 'calls' ORDER BY dst_id",
                String.class, symbolId, symbolId);
    }

    @Override
    public boolean hasAmbiguousCallers(String symbolId) {
        Boolean any = jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM edges WHERE dst_id=? AND ambiguous AND kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint'))",
                Boolean.class, symbolId);
        return Boolean.TRUE.equals(any);
    }

    @Override
    public List<String> callersByName(String repo, String name, int arity) {
        return jdbc.queryForList("""
                SELECT DISTINCT src_id FROM edges
                WHERE repo = ? AND dst_name = ? AND kind = 'calls' AND (dst_arity IS NULL OR dst_arity = ?)
                ORDER BY src_id
                """, String.class, repo, name, arity);
    }

    @Override
    public List<String> testsFor(String symbolId) {
        return jdbc.query("""
                SELECT DISTINCT e.src_id, s.file_path FROM edges e
                JOIN symbols s ON s.id = e.src_id
                WHERE e.dst_id = ? AND e.kind NOT IN ('imports', 'tests', 'overrides', 'exposes_endpoint')
                ORDER BY e.src_id
                """, (rs, i) -> io.github.vedmider.dylext.domain.model.TestPaths.isTest(rs.getString(2))
                ? rs.getString(1) : null, symbolId).stream().filter(java.util.Objects::nonNull).distinct().toList();
    }

    private static final RowMapper<Symbol> SYMBOL = (rs, i) -> new Symbol(
            rs.getString("id"), rs.getString("repo"), rs.getString("file_path"),
            rs.getString("language"), SymbolKind.valueOf(rs.getString("kind")),
            rs.getString("name"), rs.getString("symbol_path"), rs.getString("signature"),
            rs.getString("doc_first_line"), rs.getInt("start_line"), rs.getInt("end_line"),
            List.of(), rs.getString("content_hash"));

    private static final RowMapper<Skeleton> SKELETON = (rs, i) -> new Skeleton(
            rs.getString("symbol_id"), rs.getString("content_hash"),
            rs.getString("skeleton_text"), rs.getInt("token_count"));

    private static final RowMapper<Summary> SUMMARY = (rs, i) -> new Summary(
            rs.getString("symbol_id"), rs.getString("content_hash"),
            rs.getString("summary_text"), rs.getInt("build_tokens"));
}
