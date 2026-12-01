package io.github.vedmider.dylext.domain.analysis;

import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import java.util.List;

/** Payload of {@code prepare_implementation_context}: resolved targets and their evidence rows (raw order). */
public record PrepareContextPayload(List<SymbolDigest> targets, List<?> evidence) {

    public PrepareContextPayload {
        targets = targets == null ? List.of() : List.copyOf(targets);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    /** The rows as persisted {@link Evidence} (verbosity {@code full}). */
    @SuppressWarnings("unchecked")
    public List<Evidence> fullEvidence() {
        return ((List<Object>) evidence).stream().map(FullEvidenceRow::unwrap).toList();
    }
}
