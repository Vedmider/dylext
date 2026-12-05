package io.github.vedmider.dylext.domain.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S6.1-per-response-sufficiency.md (per-response hint taxonomy + precedence). */
class SufficiencyFromSpecTest {

    @Test
    void allShownNoOmittedNoLimitsIsComplete() {
        Sufficiency s = Sufficiency.of(2, 10, 10, 0, List.of(), false);
        assertThat(s.hint()).isEqualTo(Sufficiency.COMPLETE);
        assertThat(s.shown()).isEqualTo(s.total());
        assertThat(s.omitted()).isZero();
    }

    @Test
    void omittedRowsWithNoLimitsIsDrill() {
        Sufficiency s = Sufficiency.of(1, 20, 35, 15, List.of(), false);
        assertThat(s.hint()).isEqualTo(Sufficiency.DRILL);
    }

    @Test
    void anAmbiguousLimitationIsAmbiguousRegardlessOfOmitted() {
        assertThat(Sufficiency.of(1, 10, 10, 0, List.of(Limitation.UNRESOLVED_DYNAMIC_EDGES), false).hint())
                .isEqualTo(Sufficiency.AMBIGUOUS);
        assertThat(Sufficiency.of(1, 10, 10, 0, List.of(Limitation.INDEX_PARTIAL), false).hint())
                .isEqualTo(Sufficiency.AMBIGUOUS);
    }

    @Test
    void realSymbolWithNoCallersOrTestsIsComplete() {
        Sufficiency s = Sufficiency.of(1, 0, 0, 0, List.of(), false);
        assertThat(s.hint()).isEqualTo(Sufficiency.COMPLETE);
        assertThat(s.shown()).isZero();
        assertThat(s.total()).isZero();
    }

    @Test
    void nonEmptyQueryMatchingNoSymbolIsAmbiguous() {
        Sufficiency s = Sufficiency.of(0, 0, 0, 0, List.of(), true);
        assertThat(s.targetsResolved()).isZero();
        assertThat(s.hint()).isEqualTo(Sufficiency.AMBIGUOUS);
    }

    @Test
    void ambiguousOutranksDrillWhenBothApply() {
        Sufficiency s = Sufficiency.of(1, 5, 12, 7, List.of(Limitation.STALENESS_UNVERIFIED), false);
        assertThat(s.hint()).isEqualTo(Sufficiency.AMBIGUOUS);
    }

    @Test
    void nullLimitationsAreTreatedAsNoLimits() {
        assertThat(Sufficiency.of(1, 3, 3, 0, null, false).hint()).isEqualTo(Sufficiency.COMPLETE);
    }
}
