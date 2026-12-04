package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.port.out.DigestStore;
import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Resolves loose client inputs (workspace, repo, symbol name, revision) into canonical ones (§16.A, §23). */
@Component
public class RequestResolver {

    private static final Set<String> TYPES = Set.of("CLASS", "INTERFACE", "ENUM", "RECORD");
    private static final int MIN_SHA_PREFIX = 7;
    private static final int CANDIDATES_SHOWN = 5;

    private final RepoCatalogUseCase catalog;
    private final RetrieveUseCase retrieve;

    private final DigestStore digests;

    public RequestResolver(RepoCatalogUseCase catalog, RetrieveUseCase retrieve) {
        this(catalog, retrieve, null);
    }

    @Autowired
    public RequestResolver(RepoCatalogUseCase catalog, RetrieveUseCase retrieve, DigestStore digests) {
        this.catalog = catalog;
        this.retrieve = retrieve;
        this.digests = digests;
    }

    public String resolveRepo(String repo, String workspacePath) {
        boolean hasRepo = repo != null && !repo.isBlank();
        boolean hasWorkspace = workspacePath != null && !workspacePath.isBlank();
        if (!hasRepo && !hasWorkspace) {
            throw new IllegalArgumentException("missing required argument: repo or workspacePath");
        }
        if (!hasWorkspace) {
            return repo;
        }
        String fromWorkspace = repoOfWorkspace(workspacePath);
        if (hasRepo && !repo.equals(fromWorkspace)) {
            throw invalid("workspacePath belongs to repo '" + fromWorkspace + "', not '" + repo + "'");
        }
        return fromWorkspace;
    }

    public String resolveSymbol(String repo, String symbolId, String symbol) {
        if (symbolId != null && !symbolId.isBlank()) {
            return symbolId;
        }
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("missing required argument: symbolId or symbol");
        }
        if (symbol.startsWith(repo + ":") || symbol.startsWith("repo://")) {
            return normalizeSymbolId(symbol);   // a candidate id copied back from the ambiguity error (F-042)
        }
        List<SymbolDigest> exact = retrieve.searchSymbols(repo, symbol, 10).stream()
                .filter(s -> symbol.equals(s.name())).toList();
        if (exact.isEmpty()) {
            throw invalid("no symbol named '" + symbol + "' in repo " + repo + unreachableParserHint());
        }
        if (exact.size() == 1) {
            return exact.get(0).id();
        }
        List<SymbolDigest> types = exact.stream().filter(s -> TYPES.contains(s.kind())).toList();
        if (types.size() == 1) {
            return types.get(0).id();
        }
        List<String> shown = new ArrayList<>();
        java.util.stream.Stream.concat(types.stream(), exact.stream().filter(s -> !TYPES.contains(s.kind())))
                .limit(CANDIDATES_SHOWN).forEach(s -> shown.add(s.id()));
        throw invalid("ambiguous symbol name '" + symbol + "'; pass symbolId, one of: " + String.join(", ", shown));
    }

    private String unreachableParserHint() {
        List<String> down = catalog.languages().stream().filter(l -> !l.available() && l.parser() != null && l.parser().contains("unreachable"))
                .map(RepoCatalogUseCase.LanguageInfo::language).toList();
        return down.isEmpty() ? "" : " (parser unreachable for " + String.join(", ", down)
                + ": symbols in those files are not indexed)";
    }

    /** A {@code repo://} URI resolved through the stored identity to its legacy id; anything else unchanged. */
    public String normalizeSymbolId(String symbolId) {
        if (symbolId == null || !symbolId.startsWith("repo://")) {
            return symbolId;
        }
        try {
            io.github.vedmider.dylext.domain.analysis.SymbolUri.parse(symbolId);
        } catch (RuntimeException e) {
            throw invalid("malformed symbol_uri: " + symbolId);
        }
        if (symbolId.contains("/../") || symbolId.contains("/./")) {
            throw invalid("symbol_uri escapes its repo: " + symbolId);
        }
        return (digests == null ? java.util.Optional.<String>empty() : digests.idForUri(symbolId))
                .orElseThrow(() -> invalid("unknown symbol_uri " + symbolId + " (not indexed, or the repo moved on)"));
    }

    /** Stored URIs for these legacy ids (one lookup); unknown ids are absent. */
    public java.util.Map<String, String> urisFor(java.util.Collection<String> symbolIds) {
        return digests == null ? java.util.Map.of() : digests.urisForIds(symbolIds);
    }

    public void checkRevision(String repo, String revision) {
        if (revision == null || revision.isBlank() || "HEAD".equalsIgnoreCase(revision)) {
            return;
        }
        String head = catalog.epochFor(repo).commit();
        if (revision.length() >= MIN_SHA_PREFIX && head != null && head.startsWith(revision)) {
            return;
        }
        throw invalid("only the indexed HEAD revision is supported in this milestone: " + revision);
    }

    private String repoOfWorkspace(String workspacePath) {
        Path real = realPath(workspacePath);
        String best = null;
        int bestDepth = -1;
        for (RepoCatalogUseCase.RepoInfo info : catalog.listRepos()) {
            if (info.root() == null) {
                continue;
            }
            Path root = realPathOrNull(info.root());
            if (root != null && real.startsWith(root) && root.getNameCount() > bestDepth) {
                best = info.repo();
                bestDepth = root.getNameCount();
            }
        }
        if (best == null) {
            throw invalid("workspacePath is outside every indexed repo root: " + workspacePath);
        }
        return best;
    }

    private static Path realPath(String workspacePath) {
        if (workspacePath.indexOf('\0') >= 0) {
            throw invalid("workspacePath contains a NUL byte");
        }
        try {
            Path p = Path.of(workspacePath);
            if (!p.isAbsolute()) {
                throw invalid("workspacePath must be absolute: " + workspacePath);
            }
            return p.toRealPath();
        } catch (InvalidPathException e) {
            throw invalid("invalid workspacePath: " + workspacePath);
        } catch (IOException e) {
            throw invalid("workspacePath does not exist: " + workspacePath);
        }
    }

    private static Path realPathOrNull(String root) {
        try {
            return Files.exists(Path.of(root)) ? Path.of(root).toRealPath() : null;
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    private static DylextToolException invalid(String message) {
        return new DylextToolException(ErrorCode.INVALID_SCOPE, message);
    }
}
