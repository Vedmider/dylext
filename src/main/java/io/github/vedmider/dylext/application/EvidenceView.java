package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.CompactEvidence;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;

/** Renders persisted {@link Evidence} as the row served in a response, and measures its content tokens. */
final class EvidenceView {

    private static final int SIG_MAX = 160;

    private EvidenceView() {}

    static Object row(Evidence e, Verbosity v) {
        return row(e, v, null);
    }

    /** Full rows omit what the envelope already states (its revision, provider dylext_ast, freshness verified). */
    static Object row(Evidence e, Verbosity v, String envelopeRevision) {
        return v == Verbosity.FULL
                ? io.github.vedmider.dylext.domain.analysis.FullEvidenceRow.of(e, envelopeRevision) : compact(e);
    }

    static Evidence unwrap(Object row) {
        return io.github.vedmider.dylext.domain.analysis.FullEvidenceRow.unwrap(row);
    }

    static CompactEvidence compact(Evidence e) {
        String symbolPath = SymbolUri.parse(e.subjectUri()).symbolPath();
        int hash = symbolPath.indexOf('#');
        String type = hash < 0 ? symbolPath : symbolPath.substring(0, hash);
        String simple = type.substring(type.lastIndexOf('.') + 1);
        String sym = hash < 0 ? simple : simple + symbolPath.substring(hash);
        String first = e.content().lines().findFirst().orElse("");
        String sig = first.length() > SIG_MAX ? first.substring(0, SIG_MAX) : first;
        return new CompactEvidence(e.evidenceId(), e.category().wire(), sym,
                e.repoPath() + ":" + e.startLine() + "-" + e.endLine(),
                e.category() == EvidenceCategory.TEST_REF ? null : sig,
                e.certainty() == null || e.certainty() == ImpactCertainty.CONFIRMED
                        ? null : e.certainty().wire(),
                e.distance() > 1 ? e.distance() : null);
    }

    /** Tokens of what-and-where in a row; the rest of the response is metadata (§16.A overhead). */
    static int contentTokens(Evidence e, Verbosity v, Tokenizer tokenizer) {
        if (v == Verbosity.FULL) {
            return tokenizer.count(e.content()) + tokenizer.count(e.subjectUri());
        }
        CompactEvidence c = compact(e);
        return tokenizer.count(c.sym()) + tokenizer.count(c.at()) + (c.sig() == null ? 0 : tokenizer.count(c.sig()));
    }
}
