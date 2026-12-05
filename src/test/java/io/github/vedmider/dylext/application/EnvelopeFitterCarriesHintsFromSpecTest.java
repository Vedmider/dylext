package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.Sufficiency;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S6.1 and S6.2: sufficiency and dirty never change evidence and survive every rebuild. */
class EnvelopeFitterCarriesHintsFromSpecTest {

    private static final Tokenizer TOKENS = text -> text.length();
    private static final Sufficiency HINT = new Sufficiency(1, 3, 3, 0, Sufficiency.COMPLETE);

    private static AnalysisEnvelope withHints(int rows, int used) {
        return AnalysisEnvelope.builder().analysisId("A-1").repoId("r").repoRevision("abc")
                .status(AnalysisStatus.COMPLETE).payload(List.of("x".repeat(rows))).tokensUsed(used)
                .sufficiency(HINT).dirty(true).build();
    }

    @Test
    void sufficiencyAndDirtySurviveTheMetadataHeavyRebuild() {
        AnalysisEnvelope fit = EnvelopeFitter.fit(3, 0, TOKENS,
                EnvelopeFitterCarriesHintsFromSpecTest::withHints, k -> 0, 0.20);

        assertThat(fit.limitations()).contains(Limitation.METADATA_HEAVY);
        assertThat(fit.sufficiency()).isEqualTo(HINT);
        assertThat(fit.dirty()).isTrue();
    }

    @Test
    void sufficiencyAndDirtySurviveWhenNoRebuildIsNeeded() {
        AnalysisEnvelope fit = EnvelopeFitter.fit(3, 0, TOKENS,
                EnvelopeFitterCarriesHintsFromSpecTest::withHints, k -> 1_000_000, 0.20);

        assertThat(fit.limitations()).doesNotContain(Limitation.METADATA_HEAVY);
        assertThat(fit.sufficiency()).isEqualTo(HINT);
        assertThat(fit.dirty()).isTrue();
    }

    @Test
    void anEnvelopeWithoutHintsStaysWithoutThem() {
        AnalysisEnvelope plain = AnalysisEnvelope.builder().analysisId("A-2").repoId("r").repoRevision("abc")
                .status(AnalysisStatus.COMPLETE).payload(List.of("x")).build();

        assertThat(plain.sufficiency()).isNull();
        assertThat(plain.dirty()).isFalse();
    }
}
