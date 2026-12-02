package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** Payload of {@code explain_symbol}: the symbol's facts, true relationship totals and the evidence rows. */
@com.fasterxml.jackson.annotation.JsonPropertyOrder({"symbol", "callers", "tests", "callees", "otherCalls", "columns", "evidence"})
public record ExplainSymbolPayload(SymbolFacts symbol,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) int callers,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) int tests,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) int callees,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) int otherCalls,
                                   List<?> evidence) {

    public ExplainSymbolPayload {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    /** S1.11c: header of the positional full rows; absent for compact rows. */
    @com.fasterxml.jackson.annotation.JsonProperty("columns")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public List<String> columns() {
        return FullEvidenceRow.columnsFor(evidence);
    }

    /** What the symbol is; {@code doc}/{@code summary}/{@code uri} appear only when there is something to say. */
    public record SymbolFacts(String kind, String sig,
                              @JsonInclude(JsonInclude.Include.NON_EMPTY) String doc,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String summary, String at,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String uri) {
    }
}
