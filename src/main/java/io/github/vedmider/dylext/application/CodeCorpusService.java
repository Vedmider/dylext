package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Code corpus for the grounded recall provider: what to embed, and the live check of what came back (S4.11). */
@Service
public class CodeCorpusService implements CodeCorpusUseCase {

    static final List<String> KINDS = List.of("CLASS", "INTERFACE", "ENUM", "RECORD", "METHOD", "CONSTRUCTOR");
    private static final int DEFAULT_PAGE = 200;
    private static final int MAX_PAGE = 1000;
    private static final int MAX_VERIFY = 100;

    private final DigestStore store;
    private final FreshnessGate freshness;

    public CodeCorpusService(DigestStore store, FreshnessGate freshness) {
        this.store = store;
        this.freshness = freshness;
    }

    @Override
    public Page corpus(String repo, int offset, int limit) {
        freshness.ensureFresh(repo);
        if (store.repoRoot(repo).isEmpty()) {
            throw new NoSuchElementException("repo not indexed: " + repo + " - call index {repo, root} first");
        }
        int n = limit <= 0 ? DEFAULT_PAGE : Math.min(limit, MAX_PAGE);
        int from = Math.max(offset, 0);
        List<Item> items = store.symbolsPage(repo, KINDS, from, n).stream()
                .map(s -> new Item(s.id(), text(s))).toList();
        return new Page(repo, store.repoCursor(repo).orElse(null), status(Set.of(repo)), store.countSymbols(repo, KINDS), from, items);
    }

    @Override
    public Verified verify(List<String> symbolIds) {
        if (symbolIds == null || symbolIds.isEmpty()) {
            throw new IllegalArgumentException("missing required argument: ids (non-empty array)");
        }
        if (symbolIds.size() > MAX_VERIFY) {
            throw new IllegalArgumentException("at most " + MAX_VERIFY + " ids per call");
        }
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(symbolIds));
        Set<String> repos = ids.stream().map(CodeCorpusService::repoOf).filter(java.util.Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        repos.forEach(freshness::ensureFresh);
        Map<String, Symbol> found = store.findSymbols(ids).stream()
                .collect(Collectors.toMap(Symbol::id, Function.identity(), (a, b) -> a));
        List<Check> out = ids.stream().map(id -> {
            Symbol s = found.get(id);
            return s == null ? new Check(id, false, null, null, null, null, null)
                    : new Check(id, true, s.kind().name(), s.signature(), s.filePath(), s.startLine(), s.endLine());
        }).toList();
        String repo = repoOf(ids.get(0));
        return new Verified(repo == null ? null : store.repoCursor(repo).orElse(null), status(repos), out);
    }

    private static String repoOf(String id) {
        int colon = id == null ? -1 : id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : null;
    }

    private String status(Set<String> repos) {
        return repos.stream().anyMatch(freshness::isStale) ? "staleness_unverified" : "fresh";
    }

    static String text(Symbol s) {
        StringBuilder t = new StringBuilder(s.kind().name().toLowerCase(Locale.ROOT)).append(' ')
                .append(s.symbolPath());
        if (s.signature() != null && !s.signature().isBlank()) {
            t.append(" | ").append(s.signature().strip());
        }
        if (s.docFirstLine() != null && !s.docFirstLine().isBlank()) {
            t.append(" | ").append(s.docFirstLine().strip());
        }
        return t.append(" | words: ").append(String.join(" ", words(s.symbolPath() + " " + s.signature()))).toString();
    }

    /** Identifier words: split on non-alphanumerics and camelCase, lower-cased, de-duplicated. */
    static List<String> words(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (String part : text == null ? new String[0] : text.split("[^A-Za-z0-9]+")) {
            for (String w : part.split("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")) {
                if (w.length() > 1) {
                    out.add(w.toLowerCase(Locale.ROOT));
                }
            }
        }
        return List.copyOf(out);
    }
}
