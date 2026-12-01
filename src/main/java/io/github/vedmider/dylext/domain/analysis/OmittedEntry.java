package io.github.vedmider.dylext.domain.analysis;

import java.util.List;
import java.util.Objects;

/** A budget-excluded evidence category, drillable later via {@code get_evidence(analysis_id, evidence_ids)}. */
public record OmittedEntry(String category, int count, List<String> evidenceIds) {

    public OmittedEntry {
        Objects.requireNonNull(category, "category");
        evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
    }
}
