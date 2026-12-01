package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Payload of a {@code get_evidence} response: the included evidence, the requested ids not found, and (when
 * HEAD moved since the analysis) the newer commit the evidence is stale against (§16.A, ST-02).
 */
public record GetEvidencePayload(List<Evidence> evidence, @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> missing,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String supersededBy) {

    public GetEvidencePayload {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        missing = missing == null ? List.of() : List.copyOf(missing);
    }

    public GetEvidencePayload(List<Evidence> evidence, List<String> missing) {
        this(evidence, missing, null);
    }
}
