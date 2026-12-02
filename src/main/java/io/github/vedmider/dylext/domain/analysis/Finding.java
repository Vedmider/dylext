package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** A review finding (§12): only `verified_on_diff` findings are returned to the caller (S4.2). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Finding(String findingId, String ruleId, String severity, String path, int startLine, int endLine,
                      String side, String symbolId, String message, List<String> evidenceIds,
                      String validationStatus, double confidence) {

    public static final String VERIFIED = "verified_on_diff";
    public static final String REJECTED = "rejected_off_diff";

    public Finding {
        evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
    }

    public Finding with(String id, String status, List<String> evidence) {
        return new Finding(id, ruleId, severity, path, startLine, endLine, side, symbolId, message, evidence, status,
                confidence);
    }
}
