package io.github.vedmider.dylext.application;

import org.springframework.context.ApplicationEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.model.CodeEdge;
import io.github.vedmider.dylext.domain.model.Hashing;
import io.github.vedmider.dylext.domain.model.IndexGeneration;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SkeletonExtractor;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Indexes a repo root (the repo or any module folder in it): lists the files git would consider
 * (honouring .gitignore), extracts skeletons through the language router, and persists them,
 * skipping files unchanged by hash. One unreadable or unparsable file never aborts the run — it is
 * counted and reported, so the caller can see exactly what was and was not indexed.
 */
@Service
public class IndexService implements IndexUseCase {

    private static final int PROBLEM_SAMPLE = 5;
    private static final int BINARY_SNIFF_BYTES = 8000;
    /** Stored on a degraded file's MODULE hash so the next index run retries it (e.g. parser recovered). */
    private static final String RETRY_HASH_PREFIX = "unparsed:";

    private final LanguageRouter router;
    private final DigestStore store;
    private final Tokenizer tokenizer;
    private final VcsClient vcs;
    private final MeterRegistry metrics;
    private final ApplicationEventPublisher events;
    private final IndexActivity activity;
    private final SnapshotRecorder snapshots;

    public IndexService(LanguageRouter router, DigestStore store, Tokenizer tokenizer, VcsClient vcs,
                        MeterRegistry metrics) {
        this(router, store, tokenizer, vcs, metrics, new SnapshotRecorder(null), new IndexActivity(), e -> { });
    }

    public IndexService(LanguageRouter router, DigestStore store, Tokenizer tokenizer, VcsClient vcs,
                        MeterRegistry metrics, SnapshotRecorder snapshots, IndexActivity activity) {
        this(router, store, tokenizer, vcs, metrics, snapshots, activity, e -> { });
    }

    @Autowired
    public IndexService(LanguageRouter router, DigestStore store, Tokenizer tokenizer, VcsClient vcs,
                        MeterRegistry metrics, SnapshotRecorder snapshots, IndexActivity activity,
                        ApplicationEventPublisher events) {
        this.events = events;
        this.router = router;
        this.store = store;
        this.tokenizer = tokenizer;
        this.vcs = vcs;
        this.metrics = metrics;
        this.snapshots = snapshots;
        this.activity = activity;
    }

    @Override
    public IndexResult index(String repo, String root) {
        String beginHead = safeHead(root);
        activity.begin(repo, beginHead);
        WorktreeFingerprint.State tree = new WorktreeFingerprint(vcs).state(root);
        String fp = tree.fingerprint();
        java.util.Optional<String> snapshot = snapshots.begin(repo, beginHead, fp);
        try {
            IndexResult result = doIndex(repo, root);
            store.saveWorktreeState(repo, fp, tree.changes().stream().map(VcsClient.WorkingChange::path)
                    .filter(router::supports).toList());
            if (java.util.Objects.equals(beginHead, result.head())) {
                snapshots.ready(snapshot, null, () -> java.util.Objects.equals(beginHead, store.repoCursor(repo).orElse(null))
                        && java.util.Objects.equals(fp, store.worktreeFingerprint(repo).orElse(null)));
            } else {
                snapshots.failed(snapshot);
            }
            return result;
        } catch (RuntimeException e) {
            snapshots.failed(snapshot);
            throw e;
        } finally {
            activity.end(repo);
        }
    }

    /** A file a caller is waiting for goes first (target-first, specs/S2.11); otherwise walk order. */
    private String nextFile(String repo, java.util.LinkedHashSet<String> remaining) {
        for (String p = activity.pollPriority(repo); p != null; p = activity.pollPriority(repo)) {
            if (remaining.remove(p)) {
                return p;
            }
        }
        java.util.Iterator<String> it = remaining.iterator();
        String next = it.next();
        it.remove();
        return next;
    }

    private String safeHead(String root) {
        try {
            return vcs.headSha(root);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private IndexResult doIndex(String repo, String root) {
        Path base = RootPaths.requireDirectory(root);
        String rootStr = base.toString();

        // re-pointing a repo name at another folder must not leave the old folder's symbols behind
        String replaced = store.repoRoot(repo).filter(old -> !old.equals(rootStr)).orElse(null);
        boolean rebuild = store.indexGeneration(repo) < IndexGeneration.CURRENT;   // older extractor: re-extract all
        java.util.Map<String, java.util.Set<String>> reopened = new java.util.HashMap<>();
        if (replaced != null) {
            store.clearRepo(repo);
        }
        // a repo with no indexed files has no unchanged-file edges to re-bind, so the reopen pass is pure cost
        boolean fresh = store.filesInRepo(repo).isEmpty();
        store.saveRepoRoot(repo, rootStr);

        Tally tally = new Tally();
        List<DigestStore.SkippedFile> skipped = new java.util.ArrayList<>();
        java.util.LinkedHashSet<String> remaining = new java.util.LinkedHashSet<>(candidateFiles(base, rootStr));
        while (!remaining.isEmpty()) {
            String rel = nextFile(repo, remaining);
            LanguageRouter.Routing routing = router.route(rel);
            switch (routing.route()) {
                case UNSUPPORTED -> {
                    if (routing.key() != null) {
                        tally.unsupported.merge(routing.key(), 1, Integer::sum);
                    }
                    skipped.add(skippedFile(rel, routing.key()));
                }
                case UNREACHABLE -> tally.unreachable.merge(routing.key(), 1, Integer::sum);
                case PARSE -> {
                    tally.scanned++;
                    tally.record(rel, indexFileAbsolute(repo, base.resolve(rel), rel, routing.extractor(), rebuild,
                            reopened, fresh));
                }
            }
        }
        if (!fresh) {
            store.reopenEdgesTo(repo, reopened);
        }
        store.resolvePendingEdges(repo);
        store.saveIndexGeneration(repo, IndexGeneration.CURRENT);
        store.saveUnreachableLanguages(repo, tally.unreachable.keySet());
        store.saveSkippedFiles(repo, null, skipped);

        String head = vcs.headSha(rootStr);
        if (head != null) {
            store.saveRepoCursor(repo, head);
            store.saveRepoBranch(repo, vcs.currentBranch(rootStr));
        }
        recordIndexMetrics(tally);
        events.publishEvent(new RepoIndexedEvent(repo, rootStr));
        return new IndexResult(repo, tally.scanned, tally.indexed, tally.unchanged, tally.symbols,
                tally.failed, tally.degraded, tally.unsupported, tally.unreachable, tally.problems,
                vcs.currentBranch(rootStr), head, replaced);
    }

    /** Index-health counters for observability (filesFailed/degraded/parserUnreachable + symbols indexed). */
    private void recordIndexMetrics(Tally tally) {
        metrics.counter("dylext.index.files.indexed").increment(tally.indexed);
        metrics.counter("dylext.index.files.failed").increment(tally.failed);
        metrics.counter("dylext.index.files.degraded").increment(tally.degraded);
        metrics.counter("dylext.index.symbols").increment(tally.symbols);
        int unreachable = tally.unreachable.values().stream().mapToInt(Integer::intValue).sum();
        metrics.counter("dylext.index.parser.unreachable").increment(unreachable);
        int unsupported = tally.unsupported.values().stream().mapToInt(Integer::intValue).sum();
        metrics.counter("dylext.index.files.unsupported").increment(unsupported);
    }

    @Override
    public int indexFile(String repo, String root, String relativePath) {
        return indexFiles(repo, root, List.of(relativePath));
    }

    @Override
    public int indexFiles(String repo, String root, Collection<String> relativePaths) {
        store.saveRepoRoot(repo, root);
        java.util.Map<String, java.util.Set<String>> reopened = new java.util.HashMap<>();
        int symbols = 0;
        List<DigestStore.SkippedFile> skipped = new java.util.ArrayList<>();
        for (String rel : relativePaths) {
            LanguageRouter.Routing routing = router.route(rel);
            if (routing.route() == LanguageRouter.Route.PARSE) {
                symbols += Math.max(indexFileAbsolute(repo, Path.of(root).resolve(rel), rel, routing.extractor(),
                        false, reopened).symbols, 0);
            } else if (routing.route() == LanguageRouter.Route.UNSUPPORTED && Files.isRegularFile(Path.of(root, rel))) {
                skipped.add(skippedFile(rel, routing.key()));
            }
        }
        store.saveSkippedFiles(repo, relativePaths, skipped);
        store.reopenEdgesTo(repo, reopened);
        store.resolvePendingEdges(repo);   // once per batch: a resolve re-tries every pending edge of the repo (F-065)
        return symbols;
    }

    /** Files to consider, relative to {@code base}: git's view when in a work tree, else every file. */
    private List<String> candidateFiles(Path base, String rootStr) {
        Optional<List<String>> listed = vcs.listWorkingFiles(rootStr);
        if (listed.isPresent()) {
            return listed.get().stream().sorted().toList();
        }
        try (Stream<Path> walk = Files.walk(base)) {
            return walk.filter(Files::isRegularFile)
                    .map(p -> base.relativize(p).toString().replace('\\', '/'))
                    .sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("walking " + base, e);
        }
    }

    private FileOutcome indexFileAbsolute(String repo, Path file, String rel, SkeletonExtractor extractor,
                                          boolean rebuild, java.util.Map<String, java.util.Set<String>> reopened) {
        return indexFileAbsolute(repo, file, rel, extractor, rebuild, reopened, false);
    }

    // freshRepo: the repo had no indexed file, so no stored hash or symbol can exist (two queries per file saved)
    private FileOutcome indexFileAbsolute(String repo, Path file, String rel, SkeletonExtractor extractor,
                                          boolean rebuild, java.util.Map<String, java.util.Set<String>> reopened,
                                          boolean freshRepo) {
        String source;
        try {
            source = readSource(file);
        } catch (IOException e) {
            return FileOutcome.failed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        String fileHash = Hashing.sha256(source);
        Optional<String> existing = freshRepo ? Optional.empty() : store.fileContentHash(repo, rel);
        if (!rebuild && existing.isPresent() && existing.get().equals(fileHash)) {
            return FileOutcome.UNCHANGED;
        }
        List<Symbol> symbols;
        try {
            symbols = extractor.extract(repo, rel, source);
        } catch (RuntimeException parserCrash) {
            return FileOutcome.failed("parser error: " + parserCrash.getMessage());
        }
        boolean degraded = symbols.stream().anyMatch(IndexService::isUnparsedModule);
        List<Symbol> toStore = degraded ? symbols.stream().map(IndexService::retryable).toList() : symbols;

        store.atomically(() -> {
            List<Symbol> before = freshRepo ? List.of() : store.symbolsInFile(repo, rel);
            java.util.Set<String> names = changedNames(before, toStore);
            if (reopened == null) {
                store.reopenEdgesTo(repo, names);
            } else {
                names.forEach(n -> reopened.computeIfAbsent(n, k -> new java.util.HashSet<>()).add(rel));   // batched
            }
            pruneRemovedSymbols(before, toStore);
            List<Skeleton> skeletons = new java.util.ArrayList<>();
            java.util.Map<String, List<io.github.vedmider.dylext.domain.model.CodeEdge>> edges = new java.util.HashMap<>();
            for (Symbol s : toStore) {
                String text = skeletonText(s);
                skeletons.add(new Skeleton(s.id(), hashFor(s, fileHash), text, tokenizer.count(text)));
                edges.put(s.id(), callEdges(repo, s));
            }
            store.upsertFile(toStore, skeletons, edges);
        });
        return FileOutcome.indexed(realSymbolCount(toStore), degraded);
    }

    /** Non-module symbols only — matches how listRepos/fileStats count (symbol_path <> '<module>'). */
    private static final Set<String> BINARY_EXTENSIONS = Set.of("png", "jpg", "jpeg", "gif", "bmp", "ico", "webp",
            "pdf", "zip", "gz", "tgz", "jar", "war", "ear", "class", "so", "dll", "dylib", "exe", "bin", "woff",
            "woff2", "ttf", "otf", "eot", "mp3", "mp4", "mov", "avi", "wasm", "pyc", "o", "a", "7z", "rar", "xz");

    /** S5.35b: why a tracked file is not parsed; generated wins over binary/unsupported. */
    static DigestStore.SkippedFile skippedFile(String rel, String language) {
        String lower = rel.toLowerCase(java.util.Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot < 0 || dot < lower.lastIndexOf('/') ? "" : lower.substring(dot + 1);
        String kind = generatedPath(lower) ? "generated" : BINARY_EXTENSIONS.contains(ext) ? "binary" : "unsupported";
        return new DigestStore.SkippedFile(rel, language == null ? "unknown" : language, kind);
    }

    static boolean generatedPath(String rel) {
        String p = "/" + rel;
        return p.contains("/target/") || p.contains("/build/") || p.contains("/node_modules/")
                || p.contains("generated/") || p.contains("generated-sources/") || p.endsWith(".min.js")
                || p.endsWith("_pb2.py") || p.endsWith(".pb.go");
    }

    private static int realSymbolCount(List<Symbol> symbols) {
        return (int) symbols.stream().filter(s -> s.kind() != SymbolKind.MODULE).count();
    }

    /**
     * Reads a source file as UTF-8, falling back to ISO-8859-1 for legacy encodings. Binary content
     * (NUL bytes) is rejected so garbage never reaches a parser.
     */
    static String readSource(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        int sniff = Math.min(bytes.length, BINARY_SNIFF_BYTES);
        for (int i = 0; i < sniff; i++) {
            if (bytes[i] == 0) {
                throw new IOException("binary file");
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }

    private static boolean isUnparsedModule(Symbol s) {
        return s.kind() == SymbolKind.MODULE && s.signature().startsWith(Symbol.UNPARSED_PREFIX);
    }

    /** A degraded MODULE gets a hash that never equals the file hash, so the next run re-extracts it. */
    private static Symbol retryable(Symbol s) {
        if (!isUnparsedModule(s)) {
            return s;
        }
        return new Symbol(s.id(), s.repo(), s.filePath(), s.language(), s.kind(), s.name(), s.symbolPath(),
                s.signature(), s.docFirstLine(), s.startLine(), s.endLine(), s.callTargets(),
                RETRY_HASH_PREFIX + s.contentHash());
    }

    private static List<CodeEdge> callEdges(String repo, Symbol s) {
        boolean callable = s.kind() == SymbolKind.METHOD || s.kind() == SymbolKind.CONSTRUCTOR;
        boolean type = s.kind() == SymbolKind.CLASS || s.kind() == SymbolKind.INTERFACE
                || s.kind() == SymbolKind.ENUM || s.kind() == SymbolKind.RECORD;
        if (!callable && s.kind() != SymbolKind.FIELD && !type) {
            return s.callTargets().stream().filter(t -> t.startsWith("@")).map(t -> toEdge(repo, s.id(), t))
                    .filter(Objects::nonNull).distinct().toList();   // a MODULE only carries relationships
        }
        return s.callTargets().stream()
                .filter(t -> callable || t.startsWith("@") || (type ? t.startsWith("<:") : t.startsWith("^")))
                .map(t -> toEdge(repo, s.id(), t))   // "[recv.]name[/arity]" -> precise edge
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }

    /** {@code @kind:target} (specs/S5.28 part 3); null for an unknown kind or an empty target. */
    static CodeEdge relationshipEdge(String repo, String srcId, String raw) {
        int colon = raw.indexOf(':');
        if (colon < 0 || colon == raw.length() - 1) {
            return null;
        }
        String target = raw.substring(colon + 1).trim();
        switch (raw.substring(1, colon)) {
            case "endpoint" -> {
                return CodeEdge.relationship(repo, srcId, CodeEdge.EXPOSES_ENDPOINT, target, null, null);
            }
            case "overrides" -> {
                int slash = target.lastIndexOf('/');
                Integer arity = slash > 0 && target.substring(slash + 1).chars().allMatch(Character::isDigit)
                        && slash < target.length() - 1 ? Integer.valueOf(target.substring(slash + 1)) : null;
                return CodeEdge.relationship(repo, srcId, CodeEdge.OVERRIDES,
                        arity == null ? target : target.substring(0, slash), null, arity);
            }
            case "import", "tests" -> {
                int dot = target.lastIndexOf('.');
                String kind = raw.startsWith("@import") ? CodeEdge.IMPORTS : CodeEdge.TESTS;
                return dot <= 0 || dot == target.length() - 1
                        ? CodeEdge.relationship(repo, srcId, kind, target, "*", null)
                        : CodeEdge.relationship(repo, srcId, kind, target.substring(dot + 1), target.substring(0, dot),
                                null);
            }
            default -> {
                return null;
            }
        }
    }

    /** Parse a call target "[recv.]name[/arity][#T1,T2]" (or a type reference "^qualifier.Name") into an edge. */
    static CodeEdge toEdge(String repo, String srcId, String rawTarget) {
        if (rawTarget.startsWith("@")) {
            return relationshipEdge(repo, srcId, rawTarget);
        }
        if (rawTarget.startsWith("<:")) {
            int dot = rawTarget.lastIndexOf('.');
            return dot <= 2 || dot == rawTarget.length() - 1 ? null
                    : CodeEdge.supertype(repo, srcId, rawTarget.substring(dot + 1), rawTarget.substring(2, dot));
        }
        if (rawTarget.startsWith("^")) {
            int dot = rawTarget.lastIndexOf('.');
            return dot <= 1 || dot == rawTarget.length() - 1 ? null
                    : CodeEdge.typeReference(repo, srcId, rawTarget.substring(dot + 1), rawTarget.substring(1, dot));
        }
        String target = rawTarget;
        String paramTypes = null;
        int hash = target.indexOf('#');
        if (hash >= 0) {
            String types = target.substring(hash + 1);
            paramTypes = types.isBlank() ? null : types;
            target = target.substring(0, hash);
        }
        Integer arity = null;
        int slash = target.lastIndexOf('/');
        if (slash > 0 && slash < target.length() - 1
                && target.substring(slash + 1).chars().allMatch(Character::isDigit)) {
            arity = Integer.valueOf(target.substring(slash + 1));
            target = target.substring(0, slash);
        }
        int dot = target.lastIndexOf('.');
        String name = dot >= 0 && dot < target.length() - 1 ? target.substring(dot + 1) : target;
        String recv = dot > 0 ? target.substring(0, dot) : null;
        return name.isBlank() ? null : CodeEdge.call(repo, srcId, name, arity, recv, paramTypes);
    }

    // Names whose candidate set changed (symbol added or removed): their callers must be re-resolved.
    private static java.util.Set<String> changedNames(List<Symbol> before, List<Symbol> after) {
        var beforeIds = before.stream().map(Symbol::id).collect(java.util.stream.Collectors.toSet());
        var afterIds = after.stream().map(Symbol::id).collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> names = new java.util.HashSet<>();
        after.stream().filter(s -> !beforeIds.contains(s.id()) && s.kind() != SymbolKind.MODULE)
                .forEach(s -> names.add(s.name()));
        before.stream().filter(s -> !afterIds.contains(s.id()) && s.kind() != SymbolKind.MODULE)
                .forEach(s -> names.add(s.name()));
        return names;
    }

    private void pruneRemovedSymbols(List<Symbol> before, List<Symbol> current) {
        var keep = current.stream().map(Symbol::id).collect(java.util.stream.Collectors.toSet());
        for (Symbol existing : before) {
            if (!keep.contains(existing.id())) {
                store.deleteSymbol(existing.id());
            }
        }
    }

    private static String hashFor(Symbol s, String fileHash) {
        return s.kind() == SymbolKind.MODULE ? fileHash : s.contentHash();
    }

    private static String skeletonText(Symbol s) {
        if (s.kind() == SymbolKind.MODULE) {
            return s.signature();
        }
        return s.docFirstLine().isEmpty()
                ? s.signature()
                : s.signature() + "  // " + s.docFirstLine();
    }

    private record FileOutcome(Kind kind, int symbols, boolean degraded, String error) {
        enum Kind { INDEXED, UNCHANGED, FAILED }

        static final FileOutcome UNCHANGED = new FileOutcome(Kind.UNCHANGED, -1, false, null);

        static FileOutcome indexed(int symbols, boolean degraded) {
            return new FileOutcome(Kind.INDEXED, symbols, degraded, null);
        }

        static FileOutcome failed(String error) {
            return new FileOutcome(Kind.FAILED, -1, false, error);
        }
    }

    private static final class Tally {
        int scanned;
        int indexed;
        int unchanged;
        int failed;
        int degraded;
        int symbols;
        final Map<String, Integer> unsupported = new LinkedHashMap<>();
        final Map<String, Integer> unreachable = new LinkedHashMap<>();
        final List<String> problems = new ArrayList<>();

        void record(String rel, FileOutcome o) {
            switch (o.kind()) {
                case UNCHANGED -> unchanged++;
                case FAILED -> {
                    failed++;
                    problem(rel + ": " + o.error());
                }
                case INDEXED -> {
                    indexed++;
                    symbols += o.symbols();
                    if (o.degraded()) {
                        degraded++;
                        problem(rel + ": parser could not parse it (module-only entry)");
                    }
                }
            }
        }

        private void problem(String text) {
            if (problems.size() < PROBLEM_SAMPLE) {
                problems.add(text);
            }
        }
    }
}
