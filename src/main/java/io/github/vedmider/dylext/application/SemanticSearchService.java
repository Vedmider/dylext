package io.github.vedmider.dylext.application;

import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.Embedder;
import io.github.vedmider.dylext.domain.port.out.EmbeddingStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Semantic and hybrid symbol search over Dylext's own symbol vectors (specs/S5.11c). */
@Service
public class SemanticSearchService implements SemanticSearchUseCase {

    private static final int RRF_K = 60;

    private final RetrieveUseCase retrieve;
    private final DigestStore digests;
    private final EmbeddingStore embeddings;
    private final ObjectProvider<Embedder> embedder;
    private final FreshnessGate freshness;

    private final SemanticIndexer indexer;

    public SemanticSearchService(RetrieveUseCase retrieve, DigestStore digests, EmbeddingStore embeddings,
                                 ObjectProvider<Embedder> embedder, FreshnessGate freshness) {
        this(retrieve, digests, embeddings, embedder, freshness, null);
    }

    @Autowired
    public SemanticSearchService(RetrieveUseCase retrieve, DigestStore digests, EmbeddingStore embeddings,
                                 ObjectProvider<Embedder> embedder, FreshnessGate freshness, SemanticIndexer indexer) {
        this.retrieve = retrieve;
        this.digests = digests;
        this.embeddings = embeddings;
        this.embedder = embedder;
        this.freshness = freshness;
        this.indexer = indexer;
    }

    @Override
    public Result search(String repo, String query, int topK, String pathPrefix, String mode) {
        return run(repo, query, topK, pathPrefix, mode, true);
    }

    @Override
    public Result targets(String repo, String query, int topK) {
        return run(repo, query, topK, null, "hybrid", false);
    }

    private Result run(String repo, String query, int topK, String pathPrefix, String mode, boolean recorded) {
        String m = mode == null || mode.isBlank() ? "lexical" : mode.toLowerCase(java.util.Locale.ROOT);
        if (!List.of("lexical", "semantic", "hybrid").contains(m)) {
            throw new IllegalArgumentException("mode must be lexical, semantic or hybrid: " + mode);
        }
        if (digests.repoRoot(repo).isEmpty()) {
            throw new NoSuchElementException("repo not indexed: " + repo + " - call index {repo, root} first");
        }
        int k = Math.max(1, topK);
        if (m.equals("lexical")) {
            return new Result("lexical", lexical(repo, query, k, pathPrefix, recorded), List.of(), 0, 0);
        }
        freshness.ensureFresh(repo);
        if (indexer != null) {
            indexer.want(repo);
        }
        int depth = m.equals("hybrid") ? 3 * k : k;
        Callable<List<Hit>> lexicalHalf = Mdc.wrap(() -> lexical(repo, query, depth, pathPrefix, recorded));
        CompletableFuture<List<Hit>> lexicalRun = !m.equals("hybrid") ? null   // runs while embedding
                : CompletableFuture.supplyAsync(() -> {
                    try {
                        return lexicalHalf.call();
                    } catch (Exception ex) {
                        throw new CompletionException(ex);
                    }
                }, LEXICAL_HALF);
        Embedder e = embedder.getIfAvailable();
        String model;
        float[] q;
        try {
            if (e == null) {
                throw new IllegalStateException("no embedder configured");
            }
            Embedder.Batch b = e.embed(List.of(query));
            model = b.model();
            q = b.vectors().get(0);
        } catch (RuntimeException unavailable) {
            if (lexicalRun != null) {
                lexicalRun.cancel(false);
            }
            return new Result("lexical", lexical(repo, query, k, pathPrefix, recorded),
                    List.of(Limitation.SEMANTIC_UNAVAILABLE.wire()), 0, 0);
        }
        EmbeddingStore.Progress p = progress(repo, model);
        List<String> limitations = p.embedded() < p.total() ? List.of(Limitation.SEMANTIC_PARTIAL.wire()) : List.of();
        List<EmbeddingStore.Scored> near = embeddings.nearest(repo, model, q, depth, pathPrefix);
        if (m.equals("semantic")) {
            Map<String, Symbol> byId = symbols(near.stream().map(EmbeddingStore.Scored::symbolId).toList());
            List<Hit> hits = near.stream().filter(s -> byId.containsKey(s.symbolId()))
                    .map(s -> hit(byId.get(s.symbolId()), s.score())).toList();
            return new Result("semantic", hits, limitations, p.embedded(), p.total());
        }
        List<Hit> lex = lexicalRun.join();
        Map<String, Double> fused = new LinkedHashMap<>();
        for (int i = 0; i < lex.size(); i++) {
            fused.merge(lex.get(i).id(), 1.0 / (RRF_K + i + 1), Double::sum);
        }
        for (int i = 0; i < near.size(); i++) {
            fused.merge(near.get(i).symbolId(), 1.0 / (RRF_K + i + 1), Double::sum);
        }
        Map<String, Symbol> byId = symbols(new ArrayList<>(fused.keySet()));
        String exact = query == null ? "" : query.strip();
        List<Hit> hits = fused.entrySet().stream().filter(x -> byId.containsKey(x.getKey()))
                .map(x -> hit(byId.get(x.getKey()), x.getValue()))
                .sorted(Comparator.comparing((Hit h) -> !h.name().equalsIgnoreCase(exact))
                        .thenComparing(Comparator.comparingDouble(Hit::score).reversed()).thenComparing(Hit::id))
                .limit(k).toList();
        return new Result("hybrid", hits, limitations, p.embedded(), p.total());
    }

    private record CachedProgress(EmbeddingStore.Progress progress, long atNanos, String indexState) {
    }

    private static final long PROGRESS_TTL_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    // blocking JDBC must not run on the common ForkJoin pool (UC-G37.1)
    private static final Executor LEXICAL_HALF = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("dylext-semantic-lexical-", 0).factory());

    private final Map<String, CachedProgress> progressCache = new java.util.concurrent.ConcurrentHashMap<>();

    // The count over every symbol costs ~30 ms per query; it moves with embedding (TTL) and with the index (state).
    private EmbeddingStore.Progress progress(String repo, String model) {
        String key = repo + "\u0000" + model;
        String state = digests.repoCursor(repo).orElse("") + "|" + digests.graphVersion(repo) + "|"
                + digests.worktreeFingerprint(repo).orElse("");
        CachedProgress c = progressCache.get(key);
        long now = System.nanoTime();
        boolean complete = c != null && c.progress().embedded() >= c.progress().total();
        if (c == null || !c.indexState().equals(state) || (!complete && now - c.atNanos() > PROGRESS_TTL_NANOS)) {
            c = new CachedProgress(embeddings.progress(repo, model), now, state);
            progressCache.put(key, c);
        }
        return c.progress();
    }

    private List<Hit> lexical(String repo, String query, int k, String pathPrefix, boolean recorded) {
        List<RetrieveUseCase.SymbolDigest> found = !recorded ? retrieve.findSymbols(repo, query, k)
                : pathPrefix == null || pathPrefix.isBlank()
                ? retrieve.searchSymbols(repo, query, k) : retrieve.searchSymbols(repo, query, k, pathPrefix);
        return found.stream().map(d -> new Hit(d.id(), d.kind(), d.name(), d.signature(), d.docFirstLine(),
                d.startLine(), d.endLine(), 0)).toList();
    }

    private Map<String, Symbol> symbols(List<String> ids) {
        Map<String, Symbol> out = new LinkedHashMap<>();
        digests.findSymbols(ids).forEach(s -> out.put(s.id(), s));
        return out;
    }

    private static Hit hit(Symbol s, double score) {
        return new Hit(s.id(), s.kind().name(), s.name(), s.signature(), s.docFirstLine(), s.startLine(), s.endLine(),
                Math.round(score * 10_000) / 10_000.0);
    }
}
