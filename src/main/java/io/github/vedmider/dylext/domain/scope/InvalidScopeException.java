package io.github.vedmider.dylext.domain.scope;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;

/** A tool input resolved or referenced a path outside the permitted workspace scope (§23, §16.C). */
public class InvalidScopeException extends DylextToolException {

    private final String offendingPath;

    public InvalidScopeException(String offendingPath, String reason) {
        super(ErrorCode.INVALID_SCOPE, "INVALID_SCOPE: " + reason + " [path=" + offendingPath + "]");
        this.offendingPath = offendingPath;
    }

    public String offendingPath() {
        return offendingPath;
    }
}
