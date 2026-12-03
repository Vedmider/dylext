package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Objects;

/**
 * A budget-excluded evidence category, drillable later via {@code get_evidence(analysis_id, evidence_ids)};
 * {@code more} is an {@code "eA..eB"} range of further persisted ids (S5.36).
 */
public record OmittedEntry(String category, int count, List<String> evidenceIds,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String more) {

    public OmittedEntry {
        Objects.requireNonNull(category, "category");
        evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
    }

    public OmittedEntry(String category, int count, List<String> evidenceIds) {
        this(category, count, evidenceIds, null);
    }
}
