package io.github.vedmider.dylext.domain.analysis;

import java.util.List;

/**
 * Per-response, forward-looking hint of whether a workflow's first response is self-sufficient
 * (specs/S6.1). Distinct from the retrospective {@link AnalysisMetricsSummary} sufficiencyRate.
 * Derived only from values already in the envelope; adds no engine computation.
 */
public record Sufficiency(int targetsResolved, int shown, int total, int omitted, String hint) {

    public static final String COMPLETE = "complete";
    public static final String DRILL = "drill";
    public static final String AMBIGUOUS = "ambiguous";

    private static final List<Limitation> AMBIGUOUS_LIMITS = List.of(
            Limitation.UNRESOLVED_DYNAMIC_EDGES, Limitation.INDEX_PARTIAL,
            Limitation.STALENESS_UNVERIFIED);

    /** Derive the hint by precedence ambiguous &gt; drill &gt; complete (S6.1). */
    public static Sufficiency of(int targetsResolved, int shown, int total, int omitted,
                                 List<Limitation> limitations, boolean emptyQueryNoTarget) {
        String hint;
        if (emptyQueryNoTarget || hasAmbiguous(limitations)) {
            hint = AMBIGUOUS;
        } else if (omitted > 0) {
            hint = DRILL;
        } else {
            hint = COMPLETE;
        }
        return new Sufficiency(targetsResolved, shown, total, omitted, hint);
    }

    private static boolean hasAmbiguous(List<Limitation> limitations) {
        if (limitations == null) {
            return false;
        }
        return limitations.stream().anyMatch(AMBIGUOUS_LIMITS::contains);
    }
}
