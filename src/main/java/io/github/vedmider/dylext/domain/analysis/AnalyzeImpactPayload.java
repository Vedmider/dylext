package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;

/** Payload of {@code analyze_impact}: target, ranked evidence rows and the (uniform) certainty label. */
@JsonPropertyOrder({"target", "callerCount", "columns", "evidence"})
public record AnalyzeImpactPayload(@JsonInclude(JsonInclude.Include.NON_NULL) String target, List<?> evidence,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) ImpactCertainty certainty,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean ambiguousOverload,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) String capabilityNote,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) Integer callerCount) {

    public AnalyzeImpactPayload {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public AnalyzeImpactPayload(String target, List<?> evidence, ImpactCertainty certainty, boolean ambiguousOverload,
                                String capabilityNote) {
        this(target, evidence, certainty, ambiguousOverload, capabilityNote, null);
    }

    /** S1.11c: header of the positional full rows; absent for compact rows. */
    @JsonProperty("columns")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public List<String> columns() {
        return FullEvidenceRow.columnsFor(evidence);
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
