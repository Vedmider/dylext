package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.RelationshipProjection;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** One reading of an {@link Impact} for analyze_impact, explain_symbol and prepare_implementation_context (S5.4). */
record ImpactProjection(List<String> callers, List<String> tests, List<String> viaInterface, boolean degraded,
                        Set<Limitation> limitations) {

    static ImpactProjection of(Impact im, boolean pendingReopen, boolean building) {
        Set<String> testIds = new LinkedHashSet<>(im.tests());
        List<String> callers = im.callers().stream().filter(id -> !testIds.contains(id)).toList();
        Set<Limitation> limits = new LinkedHashSet<>();
        if (im.ambiguousOverload()) {
            limits.add(Limitation.UNRESOLVED_DYNAMIC_EDGES);
        }
        if (pendingReopen || building) {
            limits.add(Limitation.INDEX_PARTIAL);
        }
        boolean degraded = im.ambiguousOverload() || im.capabilityNote() != null || pendingReopen || building;
        return new ImpactProjection(callers, List.copyOf(testIds), im.viaInterface(), degraded, limits);
    }

    /** S5.14: {@code limitationDetails} for ambiguous fan-out; empty when there is none. */
    static java.util.Map<String, Object> ambiguityDetail(List<String> ambiguousCallers) {
        List<String> distinct = ambiguousCallers.stream().distinct().sorted().toList();
        if (distinct.isEmpty()) {
            return java.util.Map.of();
        }
        return java.util.Map.of(Limitation.UNRESOLVED_DYNAMIC_EDGES.wire(), java.util.Map.of(
                "ambiguousEdges", distinct.size(), "examples", distinct.subList(0, Math.min(3, distinct.size()))));
    }

    ImpactCertainty certainty(Impact im, boolean pendingReopen, String worstIncoming) {
        return im.ambiguousOverload() || pendingReopen || !viaInterface.isEmpty() ? ImpactCertainty.POTENTIAL_IMPACT
                : worstIncoming == null ? ImpactCertainty.CONFIRMED : RelationshipProjection.certainty(worstIncoming);
    }
}
