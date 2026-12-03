package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;

/** Builds self-contained {@link Evidence} (skeleton text + location + symbol_uri) shared by workflows. */
final class EvidenceAssembler {

    static final String PENDING = "pending";

    private final RetrieveUseCase retrieve;
    private final Tokenizer tokenizer;

    EvidenceAssembler(RetrieveUseCase retrieve, Tokenizer tokenizer) {
        this.retrieve = retrieve;
        this.tokenizer = tokenizer;
    }

    /** Deferred rows from ranking metadata only: location + stored token count, no text (specs/S1.18). */
    java.util.List<Evidence> stubs(java.util.List<String> symbolIds, EvidenceCategory category, String revision) {
        if (symbolIds.isEmpty()) {
            return java.util.List.of();
        }
        java.util.Map<String, RetrieveUseCase.EvidenceStub> stubs = retrieve.evidenceStubs(symbolIds);
        return symbolIds.stream().map(id -> {
            RetrieveUseCase.EvidenceStub s = stubs.get(id);
            return new Evidence(PENDING, category, SymbolUri.fromId(id), s.filePath(), s.startLine(), s.endLine(),
                    revision, "dylext_ast", Freshness.VERIFIED, "", s.tokenCount(), true);
        }).toList();
    }

    /** Reads content for the first {@code count} rows (one bulk read); the rest stay deferred. */
    java.util.List<Evidence> materializeFirst(java.util.List<Evidence> rows, int count) {
        java.util.List<Evidence> head = rows.subList(0, Math.min(count, rows.size()));
        java.util.List<Evidence> out = new java.util.ArrayList<>(materialize(head, Freshness.VERIFIED));
        out.addAll(rows.subList(head.size(), rows.size()));
        return out;
    }

    /** Content for deferred rows in one bulk read; already materialized rows pass through. */
    java.util.List<Evidence> materialize(java.util.List<Evidence> rows, Freshness freshness) {
        java.util.List<String> ids = rows.stream().filter(Evidence::isDeferred)
                .map(e -> SymbolUri.toId(e.subjectUri())).distinct().toList();
        if (ids.isEmpty()) {
            return rows;
        }
        java.util.Map<String, Digest> digests = retrieve.evidenceDigests(ids);
        return rows.stream().map(e -> {
            if (!e.isDeferred()) {
                return e;
            }
            String text = digests.get(SymbolUri.toId(e.subjectUri())).skeleton().text();
            return e.withContent(text, tokenizer.count(text), freshness);
        }).toList();
    }

    /** One bulk digest read for all rows (F-046); order follows {@code symbolIds}. */
    java.util.List<Evidence> drafts(java.util.List<String> symbolIds, EvidenceCategory category, String revision) {
        if (symbolIds.isEmpty()) {
            return java.util.List.of();
        }
        java.util.Map<String, Digest> digests = retrieve.evidenceDigests(symbolIds);
        return symbolIds.stream().map(id -> draft(id, digests.get(id), category, revision)).toList();
    }

    private Evidence draft(String symbolId, Digest d, EvidenceCategory category, String revision) {
        String content = d.skeleton().text();
        return new Evidence(PENDING, category, SymbolUri.fromId(symbolId), d.symbol().filePath(),
                d.symbol().startLine(), d.symbol().endLine(), revision, "dylext_ast",
                Freshness.VERIFIED, content, tokenizer.count(content), true);
    }

    static Evidence withId(Evidence e, String id, boolean included) {
        return new Evidence(id, e.category(), e.subjectUri(), e.repoPath(), e.startLine(), e.endLine(),
                e.revision(), e.sourceProvider(), e.freshness(), e.content(), e.tokenCost(), included, e.certainty(),
                e.distance());
    }
}
