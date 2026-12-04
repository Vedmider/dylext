package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Summary;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

/** Digest-first retrieval: cheap skeletons via outline/search, raw spans only via expand. */
@Service
public class ContextService implements RetrieveUseCase {

    private final DigestStore store;
    private final LedgerUseCase ledger;
    private final SummaryService summaries;
    private final FreshnessGate freshness;
    private final Tokenizer ledgerTokenizer;

    public ContextService(DigestStore store, LedgerUseCase ledger, SummaryService summaries, FreshnessGate freshness) {
        this(store, ledger, summaries, freshness, null);
    }

    @Autowired
    public ContextService(DigestStore store, LedgerUseCase ledger, SummaryService summaries, FreshnessGate freshness,
                          Tokenizer ledgerTokenizer) {
        this.store = store;
        this.ledger = ledger;
        this.summaries = summaries;
        this.freshness = freshness;
        this.ledgerTokenizer = ledgerTokenizer;
    }

    @Override
    public List<SymbolDigest> outline(String repo, String filePath) {
        requireIndexed(repo);
        freshness.ensureFresh(repo);
        List<Symbol> symbols = store.symbolsInFile(repo, filePath);
        if (!symbols.isEmpty() && freshness.recheckIfFilesMissing(repo, List.of(filePath))) {
            symbols = store.symbolsInFile(repo, filePath);
        }
        if (symbols.isEmpty() && freshness.isStale(repo)) {
            throw new NoSuchElementException("file not indexed yet in repo " + repo + ": " + filePath
                    + " - index behind HEAD (sync still running or failed); retry in a few seconds");
        }
        if (symbols.isEmpty()) {
            store.skippedFile(repo, filePath).ifPresent(f -> {
                throw new DylextToolException(ErrorCode.INVALID_SCOPE, "file is " + f.kind() + " (" + f.language()
                        + "), not analysable: " + filePath + " - use read_file or search_text for its text");
            });
            throw new NoSuchElementException("file not indexed in repo " + repo + ": " + filePath
                    + " - check the path (repo-relative) or (re)index the repo");
        }
        ledger.recordServed(null, "outline", servedText(symbols), wholeFiles(repo, symbols));
        return symbols.stream().map(ContextService::toDigest).toList();
    }

    @Override
    public List<SymbolDigest> searchSymbols(String repo, String query, int topK) {
        return searchSymbols(repo, query, topK, null);
    }

    @Override
    public List<SymbolDigest> searchSymbols(String repo, String query, int topK, String pathPrefix) {
        List<Symbol> symbols = search(repo, query, topK, pathPrefix);
        ledger.recordServed(null, "search_symbols", servedText(symbols), wholeFiles(repo, symbols));
        return symbols.stream().map(ContextService::toDigest).toList();
    }

    @Override
    public List<SymbolDigest> findSymbols(String repo, String query, int topK) {
        return search(repo, query, topK, null).stream().map(ContextService::toDigest).toList();
    }

    /** S5.18 UC-G18.1: longer queries are rejected; symbol names and signatures are far shorter. */
    static final int MAX_QUERY_CHARS = 1000;

    private List<Symbol> search(String repo, String query, int topK, String pathPrefix) {
        if (query != null && query.length() > MAX_QUERY_CHARS) {
            throw new IllegalArgumentException("query too long: " + query.length() + " chars (max " + MAX_QUERY_CHARS
                    + ")");
        }
        requireIndexed(repo);
        freshness.ensureFresh(repo);
        List<Symbol> symbols = rawSearch(repo, query, topK, pathPrefix);
        if (freshness.recheckIfFilesMissing(repo, symbols.stream().map(Symbol::filePath).distinct().toList())) {
            symbols = rawSearch(repo, query, topK, pathPrefix);
        }
        return symbols;
    }

    private List<Symbol> rawSearch(String repo, String query, int topK, String pathPrefix) {
        List<Symbol> symbols = store.searchSymbols(repo, query, topK, pathPrefix);
        if (symbols.isEmpty()) {
            for (String token : fuzzyTokens(query)) {          // relaxed retry for multi-word / NL queries
                symbols = store.searchSymbols(repo, token, topK, pathPrefix);
                if (!symbols.isEmpty()) {
                    break;
                }
            }
        }
        return symbols;
    }

    /** Identifier-ish tokens from a query (word + camelCase-hump splits), longest-first, for a relaxed retry. */
    static List<String> fuzzyTokens(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        java.util.LinkedHashSet<String> tokens = new java.util.LinkedHashSet<>();
        for (String word : query.split("[^A-Za-z0-9_]+")) {
            if (word.length() >= 3) {
                tokens.add(word);
            }
            for (String hump : word.split("(?<=[a-z0-9])(?=[A-Z])")) {   // camelCase / PascalCase humps
                if (hump.length() >= 3) {
                    tokens.add(hump);
                }
            }
        }
        tokens.remove(query);
        return tokens.stream()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    /** What the caller receives: one skeleton line per hit. */
    private static String servedText(List<Symbol> symbols) {
        StringBuilder sb = new StringBuilder();
        for (Symbol s : symbols) {
            sb.append(s.signature()).append('\n');
        }
        return sb.toString();
    }

    @Override
    public int wholeFileTokens(String repo, java.util.Collection<String> filePaths) {
        String root = store.repoRoot(repo).orElse(null);
        if (root == null) {
            return 0;
        }
        StringBuilder sb = new StringBuilder();
        filePaths.stream().distinct().forEach(fp -> sb.append(readWhole(Path.of(root).resolve(fp))).append('\n'));
        return ledgerTokenizer == null ? (sb.length() + 3) / 4 : ledgerTokenizer.count(sb.toString());
    }


    /** Baseline an AI would pay without Dylext: reading each distinct hit file whole. */
    private String wholeFiles(String repo, List<Symbol> symbols) {
        String root = store.repoRoot(repo).orElse(null);
        if (root == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        symbols.stream().map(Symbol::filePath).distinct()
                .forEach(fp -> sb.append(readWhole(Path.of(root).resolve(fp))).append('\n'));
        return sb.toString();
    }

    private void requireIndexed(String repo) {
        if (store.repoRoot(repo).isEmpty()) {
            throw new NoSuchElementException("repo not indexed: " + repo + " - call index {repo, root} first");
        }
    }

    @Override
    public Digest getDigest(String symbolId) {
        freshness.ensureFresh(repoOf(symbolId));
        Symbol symbol = store.findSymbol(symbolId)
                .orElseThrow(() -> new NoSuchElementException("unknown symbol: " + symbolId));
        Skeleton skeleton = store.findSkeleton(symbolId)
                .orElseThrow(() -> new NoSuchElementException("no skeleton for: " + symbolId));
        Optional<Summary> summary = summaries.summaryFor(symbol, spanOf(symbol));
        Digest digest = new Digest(symbol, skeleton, summary);
        ledger.recordServed(null, "get_digest", skeleton.text(), wholeFileOf(symbol));
        return digest;
    }

    @Override
    public java.util.Map<String, EvidenceStub> evidenceStubs(java.util.List<String> symbolIds) {
        symbolIds.stream().map(ContextService::repoOf).distinct().forEach(freshness::ensureFresh);
        java.util.Map<String, Symbol> symbols = new java.util.HashMap<>();
        store.findSymbols(symbolIds).forEach(s -> symbols.put(s.id(), s));
        java.util.Map<String, Integer> counts = store.skeletonTokenCounts(symbolIds);
        java.util.Map<String, EvidenceStub> out = new java.util.LinkedHashMap<>();
        for (String id : symbolIds) {
            Symbol s = symbols.get(id);
            Integer n = counts.get(id);
            if (s == null || n == null) {
                throw new NoSuchElementException((s == null ? "unknown symbol: " : "no skeleton for: ") + id);
            }
            out.put(id, new EvidenceStub(id, s.filePath(), s.startLine(), s.endLine(), n));
        }
        return out;
    }

    @Override
    public java.util.Map<String, Digest> evidenceDigests(java.util.List<String> symbolIds) {
        symbolIds.stream().map(ContextService::repoOf).distinct().forEach(freshness::ensureFresh);
        java.util.Map<String, Symbol> symbols = new java.util.HashMap<>();
        store.findSymbols(symbolIds).forEach(s -> symbols.put(s.id(), s));
        java.util.Map<String, Skeleton> skeletons = new java.util.HashMap<>();
        store.findSkeletons(symbolIds).forEach(k -> skeletons.put(k.symbolId(), k));
        java.util.Map<String, Digest> out = new java.util.LinkedHashMap<>();
        for (String id : symbolIds) {
            Symbol s = symbols.get(id);
            Skeleton k = skeletons.get(id);
            if (s == null || k == null) {
                throw new NoSuchElementException((s == null ? "unknown symbol: " : "no skeleton for: ") + id);
            }
            out.put(id, new Digest(s, k, Optional.empty()));
        }
        return out;
    }

    @Override
    public ExpandedSpan expand(String symbolId) {
        freshness.ensureFresh(repoOf(symbolId));
        Symbol s = store.findSymbol(symbolId)
                .orElseThrow(() -> new NoSuchElementException("unknown symbol: " + symbolId));
        String root = store.repoRoot(s.repo())
                .orElseThrow(() -> new NoSuchElementException("unknown repo root: " + s.repo()));
        Path file = Path.of(root).resolve(s.filePath());
        String span = readSpan(file, s.startLine(), s.endLine());
        ledger.recordServed(null, "expand", span, readWhole(file));
        return new ExpandedSpan(symbolId, s.filePath(), s.startLine(), s.endLine(), span);
    }

    /** Symbol ids are {@code repo:filePath:symbolPath}; the repo is the first segment. */
    private static String repoOf(String symbolId) {
        int i = symbolId == null ? -1 : symbolId.indexOf(':');
        return i > 0 ? symbolId.substring(0, i) : null;
    }

    private String wholeFileOf(Symbol symbol) {
        return store.repoRoot(symbol.repo())
                .map(root -> readWhole(Path.of(root).resolve(symbol.filePath())))
                .orElse("");
    }

    private String spanOf(Symbol symbol) {
        return store.repoRoot(symbol.repo())
                .map(root -> readSpan(Path.of(root).resolve(symbol.filePath()),
                        symbol.startLine(), symbol.endLine()))
                .orElse("");
    }

    private static String readWhole(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return "";
        }
    }

    private static String readSpan(Path file, int startLine, int endLine) {
        try {
            List<String> lines = Files.readAllLines(file);
            int from = Math.max(0, startLine - 1);
            int to = Math.min(lines.size(), endLine);
            return String.join("\n", lines.subList(from, to));
        } catch (IOException e) {
            throw new UncheckedIOException("reading span of " + file, e);
        }
    }

    private static SymbolDigest toDigest(Symbol s) {
        return new SymbolDigest(s.id(), s.kind().name(), s.name(), s.signature(),
                s.docFirstLine(), s.startLine(), s.endLine());
    }
}
