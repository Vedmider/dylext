package io.github.vedmider.dylext.domain.scope;

/**
 * Lexical §23 scope gate: canonicalize a candidate repo-relative POSIX path or reject it as
 * {@link InvalidScopeException}. Pure and deterministic — no filesystem access. Symlink and
 * real-root containment are enforced separately where a live workspace root is available.
 */
public final class RepoPathScopeGuard {

    private RepoPathScopeGuard() {}

    public static String canonicalize(String path) {
        if (path == null) {
            throw new InvalidScopeException(null, "path is null");
        }
        if (path.isBlank()) {
            throw new InvalidScopeException(path, "path is empty");
        }
        if (path.indexOf('\\') >= 0) {
            throw new InvalidScopeException(path, "backslash is not a POSIX separator");
        }
        if (path.startsWith("/")) {
            throw new InvalidScopeException(path, "absolute path");
        }
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) < 0x20) {
                throw new InvalidScopeException(path, "control character in path");
            }
        }
        StringBuilder out = new StringBuilder(path.length());
        for (String segment : path.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                throw new InvalidScopeException(path, "parent-directory traversal");
            }
            if (out.length() > 0) {
                out.append('/');
            }
            out.append(segment);
        }
        if (out.length() == 0) {
            throw new InvalidScopeException(path, "path normalizes to empty");
        }
        return out.toString();
    }
}
