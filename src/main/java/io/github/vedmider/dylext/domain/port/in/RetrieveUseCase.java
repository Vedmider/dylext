package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.model.Digest;

import java.util.List;

/**
 * Inbound port for digest-first retrieval with progressive disclosure:
 * outline/search surface cheap skeletons; getDigest returns one symbol's digest;
 * expand returns the raw source span only on demand.
 */
public interface RetrieveUseCase {

    /** File outline: every symbol's one-line skeleton, ordered by position. */
    List<SymbolDigest> outline(String repo, String filePath);

    /** Lexical symbol search over name/signature/doc; cheapest entry when the file is unknown. */
    List<SymbolDigest> searchSymbols(String repo, String query, int topK);

    /** Same search for a workflow tool's own target lookup: fresh, not recorded to the ledger (S5.5). */
    default List<SymbolDigest> findSymbols(String repo, String query, int topK) {
        return searchSymbols(repo, query, topK);
    }

    /** Search restricted to files whose repo-relative path starts with {@code pathPrefix} (e.g. a module folder). */
    default List<SymbolDigest> searchSymbols(String repo, String query, int topK, String pathPrefix) {
        if (pathPrefix == null || pathPrefix.isBlank()) {
            return searchSymbols(repo, query, topK);
        }
        throw new UnsupportedOperationException("path-scoped search not supported");
    }

    /** Full digest (skeleton + optional summary) for one symbol. */
    Digest getDigest(String symbolId);

    /**
     * Digests backing workflow evidence rows, in {@code symbolIds} order. Not recorded to the ledger (rows are
     * persisted evidence, not served digests); an unknown id fails the whole call like {@link #getDigest}.
     */
    default java.util.Map<String, Digest> evidenceDigests(List<String> symbolIds) {
        return eachDigest(this, symbolIds);
    }

    /** Ranking metadata only (location + stored skeleton token count, no text), in order (specs/S1.18). */
    default java.util.Map<String, EvidenceStub> evidenceStubs(List<String> symbolIds) {
        return eachStub(this, symbolIds);
    }

    static java.util.Map<String, EvidenceStub> eachStub(RetrieveUseCase retrieve, List<String> symbolIds) {
        java.util.Map<String, EvidenceStub> out = new java.util.LinkedHashMap<>();
        symbolIds.forEach(id -> {
            Digest d = retrieve.getDigest(id);
            out.put(id, new EvidenceStub(id, d.symbol().filePath(), d.symbol().startLine(), d.symbol().endLine(),
                    d.skeleton().tokenCount()));
        });
        return out;
    }

    /** Tokens of reading these repo-relative files whole: the grep-and-read baseline of a workflow answer. */
    default int wholeFileTokens(String repo, java.util.Collection<String> filePaths) {
        return 0;
    }

    record EvidenceStub(String symbolId, String filePath, int startLine, int endLine, int tokenCount) {
    }

    static java.util.Map<String, Digest> eachDigest(RetrieveUseCase retrieve, List<String> symbolIds) {
        java.util.Map<String, Digest> out = new java.util.LinkedHashMap<>();
        symbolIds.forEach(id -> out.put(id, retrieve.getDigest(id)));
        return out;
    }

    /** Raw source span for exactly one symbol, read from disk by its stored line range. */
    ExpandedSpan expand(String symbolId);

    /** One-line serving view surfaced by outline/search. */
    record SymbolDigest(String id, String kind, String name, String signature, String docFirstLine,
                        int startLine, int endLine) {
    }

    record ExpandedSpan(String symbolId, String filePath, int startLine, int endLine, String source) {
    }
}
