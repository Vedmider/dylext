package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** Payload of {@code analyze_impact}: target, ranked evidence rows and the (uniform) certainty label. */
public record AnalyzeImpactPayload(@JsonInclude(JsonInclude.Include.NON_NULL) String target, List<?> evidence,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) ImpactCertainty certainty,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean ambiguousOverload,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) String capabilityNote) {

    public AnalyzeImpactPayload {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    /** Absent {@code certainty} means {@code confirmed} (the default is not repeated on the wire). */
    public ImpactCertainty effectiveCertainty() {
        return certainty == null ? ImpactCertainty.CONFIRMED : certainty;
    }

    public static ImpactCertainty wire(ImpactCertainty c) {
        return c == ImpactCertainty.CONFIRMED ? null : c;
    }

    /** The rows as persisted {@link Evidence} (verbosity {@code full}). */
    @SuppressWarnings("unchecked")
    public List<Evidence> fullEvidence() {
        return ((List<Object>) evidence).stream().map(FullEvidenceRow::unwrap).toList();
    }
}
