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

    Evidence draft(String symbolId, EvidenceCategory category, String revision) {
        Digest d = retrieve.getDigest(symbolId);
        String content = d.skeleton().text();
        return new Evidence(PENDING, category, SymbolUri.fromId(symbolId), d.symbol().filePath(),
                d.symbol().startLine(), d.symbol().endLine(), revision, "dylext_ast",
                Freshness.VERIFIED, content, tokenizer.count(content), true);
    }

    static Evidence withId(Evidence e, String id, boolean included) {
        return new Evidence(id, e.category(), e.subjectUri(), e.repoPath(), e.startLine(), e.endLine(),
                e.revision(), e.sourceProvider(), e.freshness(), e.content(), e.tokenCost(), included);
    }
}
