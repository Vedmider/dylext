package io.github.vedmider.dylext.domain.scope;

/** A tool input resolved or referenced a path outside the permitted workspace scope (§23). */
public class InvalidScopeException extends RuntimeException {

    public static final String CODE = "INVALID_SCOPE";

    private final String offendingPath;

    public InvalidScopeException(String offendingPath, String reason) {
        super("INVALID_SCOPE: " + reason + " [path=" + offendingPath + "]");
        this.offendingPath = offendingPath;
    }

    public String code() {
        return CODE;
    }

    public String offendingPath() {
        return offendingPath;
    }
}
