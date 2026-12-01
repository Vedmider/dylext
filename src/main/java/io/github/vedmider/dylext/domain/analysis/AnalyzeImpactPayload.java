package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/** Payload of {@code analyze_impact}: target, included evidence and per-item certainty (raw order). */
public record AnalyzeImpactPayload(String target, List<Evidence> evidence,
                                   Map<String, ImpactCertainty> certainty, boolean ambiguousOverload,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) String capabilityNote) {

    public AnalyzeImpactPayload {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        certainty = certainty == null ? Map.of() : Map.copyOf(certainty);
    }
}
