package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import java.util.List;

/** Payload of {@code prepare_implementation_context}: resolved targets and their evidence rows (raw order). */
@com.fasterxml.jackson.annotation.JsonPropertyOrder({"targets", "columns", "evidence"})
public record PrepareContextPayload(List<SymbolDigest> targets, List<?> evidence) {

    public PrepareContextPayload {
        targets = targets == null ? List.of() : List.copyOf(targets);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    /** S1.11c: header of the positional full rows; absent for compact rows. */
    @com.fasterxml.jackson.annotation.JsonProperty("columns")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public List<String> columns() {
        return FullEvidenceRow.columnsFor(evidence);
    }

    /** The rows as persisted {@link Evidence} (verbosity {@code full}). */
    @SuppressWarnings("unchecked")
    public List<Evidence> fullEvidence() {
        return ((List<Object>) evidence).stream().map(FullEvidenceRow::unwrap).toList();
    }
}
