package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.14-limitation-details.md (UC-G14.1, UC-G14.2). */
class ImpactProjectionTest {

    @Test
    void ambiguousFanOutIsDetailedWithCountAndExamples() {
        Map<String, Object> d = ImpactProjection.ambiguityDetail(List.of("r:d.java:D#d()", "r:a.java:A#a()",
                "r:c.java:C#c()", "r:b.java:B#b()", "r:a.java:A#a()"));

        @SuppressWarnings("unchecked")
        Map<String, Object> u = (Map<String, Object>) d.get("unresolved_dynamic_edges");
        assertThat(u.get("ambiguousEdges")).isEqualTo(4);
        assertThat(u.get("examples")).isEqualTo(List.of("r:a.java:A#a()", "r:b.java:B#b()", "r:c.java:C#c()"));
    }

    @Test
    void noAmbiguityGivesNoDetail() {
        assertThat(ImpactProjection.ambiguityDetail(List.of())).isEmpty();
    }
}
