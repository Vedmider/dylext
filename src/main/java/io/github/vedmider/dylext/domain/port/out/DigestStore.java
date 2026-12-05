package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.model.CodeEdge;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Summary;
import io.github.vedmider.dylext.domain.model.Symbol;

import java.util.List;
import java.util.Optional;

/** Persists static context (symbols + skeletons + optional summaries) and answers digest lookups. */
public interface DigestStore {

    /** Upsert a symbol and its skeleton together (one indexed unit). */
    void upsert(Symbol symbol, Skeleton skeleton);

    /** One file's symbols, skeletons and outgoing edges in a few batched statements (S5.31 UC-G31.6). */
    default void upsertFile(List<Symbol> symbols, List<Skeleton> skeletons,
                            java.util.Map<String, List<io.github.vedmider.dylext.domain.model.CodeEdge>> edgesBySource) {
        for (int i = 0; i < symbols.size(); i++) {
            upsert(symbols.get(i), skeletons.get(i));
            replaceEdgesFrom(symbols.get(i).id(), edgesBySource.getOrDefault(symbols.get(i).id(), List.of()));
        }
    }

    Optional<Symbol> findSymbol(String symbolId);

    Optional<Skeleton> findSkeleton(String symbolId);

    /** Bulk {@link #findSymbol}; unknown ids are absent, order unspecified. */
    default List<Symbol> findSymbols(java.util.Collection<String> symbolIds) {
        return symbolIds.stream().map(this::findSymbol).flatMap(Optional::stream).toList();
    }

    /** Stored skeleton token counts without the text (specs/S1.18); unknown ids are absent. */
    default java.util.Map<String, Integer> skeletonTokenCounts(java.util.Collection<String> symbolIds) {
        java.util.Map<String, Integer> out = new java.util.HashMap<>();
        findSkeletons(symbolIds).forEach(k -> out.put(k.symbolId(), k.tokenCount()));
        return out;
    }

    /** Bulk {@link #findSkeleton}; unknown ids are absent, order unspecified. */
    default List<Skeleton> findSkeletons(java.util.Collection<String> symbolIds) {
        return symbolIds.stream().map(this::findSkeleton).flatMap(Optional::stream).toList();
    }

    /** All symbols of a file, ordered by start line (drives {@code outline}). */
    List<Symbol> symbolsInFile(String repo, String filePath);

    /** Symbols of the given kinds in id order, for corpus export (S4.11). */
    default List<Symbol> symbolsPage(String repo, java.util.Collection<String> kinds, int offset, int limit) {
        return List.of();
    }

    default int countSymbols(String repo, java.util.Collection<String> kinds) {
        return 0;
    }

    /** The content hash stored for a file's MODULE symbol, if indexed (drives incremental skip). */
    Optional<String> fileContentHash(String repo, String filePath);

    /** Distinct indexed file paths for a repo. */
    List<String> filesInRepo(String repo);

    /** Lexical search over name/signature/doc within a repo, best matches first. */
    default List<Symbol> searchSymbols(String repo, String query, int topK) {
        return searchSymbols(repo, query, topK, null);
    }

    /** Search limited to files whose path starts with {@code pathPrefix} (null/blank = whole repo). */
    List<Symbol> searchSymbols(String repo, String query, int topK, String pathPrefix);

    void saveSummary(Summary summary);

    Optional<Summary> findSummary(String symbolId);

    /** Remove a symbol (cascades to its skeleton and summary). */
    void deleteSymbol(String symbolId);

    /** Remove all symbols of a file (cascades). */
    void deleteFile(String repo, String filePath);

    /** Forget everything indexed for a repo (symbols, skeletons, summaries, edges, sync cursor); keeps no root. */
    void clearRepo(String repo);

    /** Run several writes as one unit (one commit). Default: just run them. */
    default void atomically(Runnable work) {
        work.run();
    }

    /** Record where a repo's working tree lives (for reading raw spans on expand). */
    void saveRepoRoot(String repo, String root);

    Optional<String> repoRoot(String repo);

    /** A tracked file the indexer does not parse; {@code kind}: generated | binary | unsupported (S5.35b). */
    record SkippedFile(String path, String language, String kind) {
    }

    /** Replace the repo's skipped files ({@code paths} null) or only those under {@code paths}. */
    default void saveSkippedFiles(String repo, java.util.Collection<String> paths, java.util.List<SkippedFile> files) {
    }

    default Optional<SkippedFile> skippedFile(String repo, String path) {
        return Optional.empty();
    }

    /** Languages whose files the last full index skipped because their parser was unreachable (S1.19). */
    default void saveUnreachableLanguages(String repo, java.util.Set<String> languages) {
    }

    default java.util.Set<String> unreachableLanguages(String repo) {
        return java.util.Set.of();
    }

    /** Persist the git sha last indexed for a repo (incremental-sync cursor). */
    void saveRepoCursor(String repo, String sha);

    /** The branch the owner indexed (S5.30 UC-G30.6); a null branch (detached HEAD) is stored as null. */
    default void saveRepoBranch(String repo, String branch) {
    }

    default Optional<String> repoBranch(String repo) {
        return Optional.empty();
    }

    /** Generation that built the repo's index (0 = unknown/pre-versioning). */
    default int indexGeneration(String repo) {
        return io.github.vedmider.dylext.domain.model.IndexGeneration.CURRENT;
    }

    default void saveIndexGeneration(String repo, int generation) {
    }

    /** Return edges targeting any of {@code names} to pending (collapsing fan-outs) so they resolve against new candidates. */
    default void reopenEdgesTo(String repo, java.util.Collection<String> names) {
    }

    /** As {@link #reopenEdgesTo(String, java.util.Collection)}, remembering which files changed each name (UC-G31.8). */
    default void reopenEdgesTo(String repo, java.util.Map<String, java.util.Set<String>> filesByName) {
        reopenEdgesTo(repo, filesByName.keySet());
    }

    Optional<String> repoCursor(String repo);

    /** Bumped whenever the repo's live call graph changes (F-040); a snapshot answers only at the version it captured. */
    default long graphVersion(String repo) {
        return 0L;
    }

    /** True while some edge of the repo awaits a deferred (hot-name / over-cap) reopen (specs/S2.10). */
    default boolean hasPendingReopen(String repo) {
        return false;
    }

    /** {@link #hasPendingIncoming} for any of {@code symbolIds}, in one call. */
    default boolean anyPendingIncoming(java.util.Collection<String> symbolIds) {
        return symbolIds.stream().anyMatch(this::hasPendingIncoming);
    }

    default boolean hasPendingIncoming(String symbolId) {
        return false;
    }

    default List<String> reposWithPendingReopen() {
        return List.of();
    }

    /** Re-resolves a batch of deferred names; returns how many edges were processed. */
    default int drainPendingReopen(String repo, int batch) {
        return 0;
    }

    /** Assigns the relationship dimensions to unclassified or re-bound edges of the repo (specs/S2.8). */
    default void classifyEdges(String repo) {
    }

    default List<String> incomingCertainties(String symbolId) {
        return List.of();
    }

    /** Legacy id of the symbol stored under this canonical {@code repo://} URI (specs/S2.7). */
    default Optional<String> idForUri(String symbolUri) {
        return Optional.empty();
    }

    default Optional<String> uriForId(String symbolId) {
        return Optional.empty();
    }

    /** Stored {@code symbol_uri} of each known id, in one lookup; unknown ids are absent from the map. */
    default java.util.Map<String, String> urisForIds(java.util.Collection<String> symbolIds) {
        return java.util.Map.of();
    }

    /** Uncommitted paths the index currently reflects (specs/S2.9); empty when none. */
    default List<String> dirtyPaths(String repo) {
        return List.of();
    }

    /** Fingerprint of the working tree the index reflects; empty when clean. */
    default Optional<String> worktreeFingerprint(String repo) {
        return Optional.empty();
    }

    default void saveWorktreeState(String repo, String fingerprint, List<String> dirtyPaths) {
    }

    /** Replace all outgoing edges for a source symbol (called on (re)index of its file). */
    void replaceEdgesFrom(String srcId, List<CodeEdge> edges);

    /** Resolve pending edges (dst_id null) to symbol ids by matching the called method name. */
    void resolvePendingEdges(String repo);

    /** Resolves only pending edges whose target name is in {@code names} (a mid-index answer, specs/S5.27). */
    default void resolvePendingEdgesFor(String repo, java.util.Collection<String> names) {
        resolvePendingEdges(repo);
    }

    /** Symbol ids that call the given symbol (resolved edges). */
    List<String> callersOf(String symbolId);

    /** Resolved declared supertypes of a type (specs/S2.13). */
    /** Sources of bound relationship edges of {@code kind} (S5.28 part 3) to any of {@code dstIds}. */
    default List<String> relationshipSources(String kind, List<String> dstIds) {
        return List.of();
    }

    /** Methods overriding {@code methodName} whose owner (transitively) extends {@code ownerType} (S5.28 part 3). */
    default List<String> overriders(String repo, String methodName, String ownerType) {
        return List.of();
    }

    /** {@code "VERB /path"} routes exposed by any of {@code srcIds}, by source id (S5.28 part 3). */
    default java.util.Map<String, List<String>> endpointsOf(List<String> srcIds) {
        return java.util.Map.of();
    }

    default List<String> supertypesOf(String typeId) {
        return List.of();
    }

    /** Types declaring {@code typeId} as a supertype (specs/S2.13). */
    default List<String> subtypesOf(String typeId) {
        return List.of();
    }

    /** Bulk callers/tests/ambiguity/certainties for many targets (F-046). */
    default GraphReader.Incoming incoming(List<String> symbolIds) {
        return GraphReader.Incoming.each(symbolIds, this::callersOf, this::testsFor, this::hasAmbiguousCallers,
                this::incomingCertainties);
    }

    /** Resolved repo symbols that {@code symbolId} calls (outgoing edges with a resolved target). */
    List<String> calleesOf(String symbolId);

    /** True when any resolved caller edge into the symbol is an un-split same-arity overload best-guess. */
    default boolean hasAmbiguousCallers(String symbolId) {
        return false;
    }

    /** Caller symbol ids whose file path looks like a test (contains "test", case-insensitive). */
    List<String> testsFor(String symbolId);

    /** S5.9: sources of live CALLS edges to {@code name} with {@code arity} parameters (or unknown arity). */
    default List<String> callersByName(String repo, String name, int arity) {
        return List.of();
    }

    /** One row per known repo with indexed file and symbol counts. */
    List<RepoRow> listRepos();

    /** Per indexed file: language and number of real symbols. */
    List<FileStat> fileStats(String repo);

    record RepoRow(String repo, String root, String cursor, int files, int symbols) {
    }

    record FileStat(String path, String language, int symbols) {
    }
}
