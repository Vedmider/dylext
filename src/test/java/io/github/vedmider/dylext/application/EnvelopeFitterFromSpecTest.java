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
    void aZeroBudgetIsUnboundedAndKeepsEveryRow() {
        AnalysisEnvelope fit = EnvelopeFitter.fit(3, 0, TOKENS, EnvelopeFitterFromSpecTest::envelope);

        assertThat((List<String>) fit.payload()).containsExactly("x".repeat(30));
    }

    @Test
    void oneTokenLessThanExactDropsARow() {
        int size = EnvelopeFitter.measure(envelope(3, 0), TOKENS);
        int exact = EnvelopeFitter.measure(envelope(3, size), TOKENS) + RESERVE;

        AnalysisEnvelope fit = EnvelopeFitter.fit(3, exact - 1, TOKENS, EnvelopeFitterFromSpecTest::envelope);

        assertThat((List<String>) fit.payload()).containsExactly("x".repeat(20));
    }

    private static AnalysisEnvelope wide(int rows, int used) {
        return AnalysisEnvelope.builder().analysisId("A-1").repoId("r").repoRevision("abc")
                .status(AnalysisStatus.COMPLETE).payload(List.of("x".repeat(100 * rows))).tokensUsed(used).build();
    }

    @Test
    void theMetadataHeavyFlagNeverPushesTheResponseOverTheBudget() {
        int size = EnvelopeFitter.measure(wide(3, 0), TOKENS);
        int exact = EnvelopeFitter.measure(wide(3, size), TOKENS) + RESERVE;

        AnalysisEnvelope fit = EnvelopeFitter.fit(3, exact, TOKENS, EnvelopeFitterFromSpecTest::wide, k -> 0, 0.20);

        assertThat(fit.limitations()).as("content 0 -> metadata_heavy").isNotEmpty();
        assertThat(EnvelopeFitter.measure(fit, TOKENS) + RESERVE).isLessThanOrEqualTo(exact);
        assertThat(fit.tokensUsed()).isLessThanOrEqualTo(exact);
        assertThat((List<String>) fit.payload()).as("the flag costs a row").containsExactly("x".repeat(200));
    }

    /** The pre-S5.31 algorithm: the largest k, scanning down from all rows. */
    private static int linearFit(int rows, int budget) {
        for (int k = rows; k >= 0; k--) {
            int size = EnvelopeFitter.measure(wide(k, 0), TOKENS);
            if (Math.max(size, EnvelopeFitter.measure(wide(k, size), TOKENS)) + RESERVE <= budget) {
                return k;
            }
        }
        return -1;
    }

    @Test
    void binarySearchFitEqualsLinearFitAndMeasuresLogarithmicallyOften() {
        int rows = 300;
        int full = EnvelopeFitter.measure(wide(rows, 0), TOKENS);
        for (int budget = 150; budget < full + 50; budget += 997) {
            int expected = linearFit(rows, budget);
            int[] builds = {0};
            int b = budget;
            AnalysisEnvelope fit = EnvelopeFitter.fit(rows, b, TOKENS, (k, used) -> {
                builds[0]++;
                return wide(k, used);
            });
            assertThat(((List<String>) fit.payload()).get(0).length() / 100).as("budget " + b).isEqualTo(expected);
            assertThat(builds[0]).as("builds for budget " + b).isLessThanOrEqualTo(40);
        }
    }
}
