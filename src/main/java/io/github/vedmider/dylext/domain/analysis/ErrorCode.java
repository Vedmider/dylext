package io.github.vedmider.dylext.domain.analysis;

/** Canonical tool error codes with agent recovery hints (§16.C). */
public enum ErrorCode {
    INVALID_SCOPE("Verify the workspace path, Git status, or symbol URI spelling before retrying."),
    INDEX_NOT_READY("Wait briefly and retry; background indexing continues to completion."),
    ANALYSIS_EXPIRED("Re-run the parent analysis tool to obtain a fresh analysis_id."),
    BUDGET_EXCEEDED("Retry with a larger token_budget or narrow the target symbol/file scope."),
    INTERNAL_ERROR("Inspect stderr logs or fall back to standard local file inspection."),
    STORE_UNAVAILABLE("The index store is unreachable; retry in a few seconds (no Dylext restart is needed).");

    private final String recoveryHint;

    ErrorCode(String recoveryHint) {
        this.recoveryHint = recoveryHint;
    }

    public String wire() {
        return name();
    }

    public String recoveryHint() {
        return recoveryHint;
    }

    public static ErrorCode fromWire(String wire) {
        for (ErrorCode c : values()) {
            if (c.name().equals(wire)) {
                return c;
            }
        }
        throw new IllegalArgumentException("unknown ErrorCode wire value: " + wire);
    }
}
