package io.github.vedmider.dylext.domain.analysis;

import java.util.List;

/** Payload of a {@code get_evidence} response: the included evidence and the requested ids not found. */
public record GetEvidencePayload(List<Evidence> evidence, List<String> missing) {

    public GetEvidencePayload {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        missing = missing == null ? List.of() : List.copyOf(missing);
    }
}
