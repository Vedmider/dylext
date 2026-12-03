package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import java.util.List;

/** Payload of {@code prepare_implementation_context}: resolved targets and their evidence rows (raw order). */
@com.fasterxml.jackson.annotation.JsonPropertyOrder({"targets", "rules", "columns", "evidence"})
public record PrepareContextPayload(List<SymbolDigest> targets,
                                    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Rule> rules, List<?> evidence) {

    public PrepareContextPayload {
        targets = targets == null ? List.of() : List.copyOf(targets);
        rules = rules == null ? List.of() : List.copyOf(rules);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public PrepareContextPayload(List<SymbolDigest> targets, List<?> evidence) {
        this(targets, List.of(), evidence);
    }

    /** A review rule whose scope covers a target file (S5.8); {@code forbid} only when the rule has one. */
    public record Rule(String id, String source, String scope, String text,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String forbid,
                       @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean truncated,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String linkedText) {
        public Rule(String id, String source, String scope, String text, String forbid) {
            this(id, source, scope, text, forbid, false, null);
        }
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
