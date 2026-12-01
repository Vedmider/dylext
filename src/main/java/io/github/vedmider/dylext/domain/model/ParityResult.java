package io.github.vedmider.dylext.domain.model;

import java.util.List;

/** One dual-read comparison of global vs snapshot callers (specs/S2.6). */
public record ParityResult(String analysisId, String repo, String symbolId, String snapshotId, String outcome,
                           int globalCount, int snapshotCount, List<String> missingSample, List<String> extraSample) {

    public ParityResult {
        missingSample = missingSample == null ? List.of() : List.copyOf(missingSample);
        extraSample = extraSample == null ? List.of() : List.copyOf(extraSample);
    }
}
