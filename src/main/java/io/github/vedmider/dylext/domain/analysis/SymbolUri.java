package io.github.vedmider.dylext.domain.analysis;

import io.github.vedmider.dylext.domain.scope.RepoPathScopeGuard;

/** Canonical {@code repo://<repo>/<path>#<symbolPath>} view of a current {@code repo:path:symbolPath} id (§3). */
public record SymbolUri(String repo, String path, String symbolPath) {

    private static final String SCHEME = "repo://";

    public static String fromId(String symbolId) {
        if (symbolId == null || symbolId.isBlank()) {
            throw new IllegalArgumentException("symbol id is blank");
        }
        int first = symbolId.indexOf(':');
        int second = first < 0 ? -1 : symbolId.indexOf(':', first + 1);
        if (second < 0) {
            throw new IllegalArgumentException("symbol id must be repo:path:symbolPath: " + symbolId);
        }
        String repo = symbolId.substring(0, first);
        String path = symbolId.substring(first + 1, second);
        String symbolPath = symbolId.substring(second + 1);
        if (repo.isEmpty() || path.isEmpty() || symbolPath.isEmpty()) {
            throw new IllegalArgumentException("symbol id has an empty component: " + symbolId);
        }
        return SCHEME + repo + "/" + RepoPathScopeGuard.canonicalize(path) + "#" + symbolPath;
    }

    public static SymbolUri parse(String uri) {
        if (uri == null || !uri.startsWith(SCHEME)) {
            throw new IllegalArgumentException("not a repo:// symbol uri: " + uri);
        }
        String rest = uri.substring(SCHEME.length());
        int slash = rest.indexOf('/');
        int hash = slash < 0 ? -1 : rest.indexOf('#', slash);
        if (slash <= 0 || hash < 0 || hash == slash + 1 || hash == rest.length() - 1) {
            throw new IllegalArgumentException("malformed symbol uri: " + uri);
        }
        return new SymbolUri(rest.substring(0, slash), rest.substring(slash + 1, hash),
                rest.substring(hash + 1));
    }

    public static String toId(String symbolUri) {
        SymbolUri u = parse(symbolUri);
        return u.repo + ":" + u.path + ":" + u.symbolPath;
    }
}
