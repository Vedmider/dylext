package io.github.vedmider.dylext.domain.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Authored from specs/S2.8-relationship-dimensions.md (3-value projection). */
class RelationshipProjectionFromSpecTest {

    @Test
    void eachCertaintyProjectsToTheRetiredStatusAndTheWireLabel() {
        assertThat(RelationshipProjection.legacyStatus("direct")).isEqualTo("Confirmed");
        assertThat(RelationshipProjection.legacyStatus("potential")).isEqualTo("Potential impact");
        assertThat(RelationshipProjection.legacyStatus("speculative")).isEqualTo("Unknown");
        assertThat(RelationshipProjection.certainty("direct")).isEqualTo(ImpactCertainty.CONFIRMED);
        assertThat(RelationshipProjection.certainty("potential")).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
        assertThat(RelationshipProjection.certainty("speculative")).isEqualTo(ImpactCertainty.UNKNOWN);
    }

    @Test
    void theWorstOfSeveralCertaintiesWins() {
        assertThat(RelationshipProjection.worst("direct", "potential")).isEqualTo("potential");
        assertThat(RelationshipProjection.worst("speculative", "potential")).isEqualTo("speculative");
        assertThat(RelationshipProjection.worst(null, "direct")).isEqualTo("direct");
        assertThat(RelationshipProjection.worst(null, null)).isNull();
    }

    @Test
    void anUnknownValueIsRejected() {
        assertThatThrownBy(() -> RelationshipProjection.legacyStatus("maybe")).isInstanceOf(IllegalArgumentException.class);
    }
}
