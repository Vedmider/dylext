package io.github.vedmider.dylext.domain.analysis;

import java.util.Objects;

/** The single error type every tool emits, carrying a canonical {@link ErrorCode} (§16.C). */
public class DylextToolException extends RuntimeException {

    private final ErrorCode errorCode;

    public DylextToolException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    public String code() {
        return errorCode.wire();
    }

    public String recoveryHint() {
        return errorCode.recoveryHint();
    }
}
