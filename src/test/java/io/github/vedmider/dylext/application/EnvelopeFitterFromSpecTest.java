package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.11-compact-evidence-and-budget.md (budget fits the whole response), not from the code. */
@SuppressWarnings("unchecked")
class EnvelopeFitterFromSpecTest {

    private static final Tokenizer TOKENS = text -> text.length();
    private static final int RESERVE = 4;

    private static AnalysisEnvelope envelope(int rows, int used) {
        return AnalysisEnvelope.builder().analysisId("A-1").repoId("r").repoRevision("abc")
                .status(AnalysisStatus.COMPLETE).payload(List.of("x".repeat(10 * rows))).tokensUsed(used).build();
    }

    @Test
    void aBudgetThatExactlyFitsTheEnvelopePlusTheReserveKeepsAllRows() {
        int size = EnvelopeFitter.measure(envelope(3, 0), TOKENS);
        int exact = EnvelopeFitter.measure(envelope(3, size), TOKENS) + RESERVE;

        AnalysisEnvelope fit = EnvelopeFitter.fit(3, exact, TOKENS, EnvelopeFitterFromSpecTest::envelope);

        assertThat((List<String>) fit.payload()).containsExactly("x".repeat(30));
    }

    @Test
    void oneTokenLessThanExactDropsARow() {
        int size = EnvelopeFitter.measure(envelope(3, 0), TOKENS);
        int exact = EnvelopeFitter.measure(envelope(3, size), TOKENS) + RESERVE;

        AnalysisEnvelope fit = EnvelopeFitter.fit(3, exact - 1, TOKENS, EnvelopeFitterFromSpecTest::envelope);

        assertThat((List<String>) fit.payload()).containsExactly("x".repeat(20));
    }
}
