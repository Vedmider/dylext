package io.github.vedmider.dylext.domain.analysis;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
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
        return SCHEME + encode(repo, "%/ #?") + "/" + encode(RepoPathScopeGuard.canonicalize(path), "% #?") + "#"
                + encode(symbolPath, "% ");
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
        return new SymbolUri(decode(rest.substring(0, slash)), decode(rest.substring(slash + 1, hash)),
                decode(rest.substring(hash + 1)));
    }

    public static String toId(String symbolUri) {
        SymbolUri u = parse(symbolUri);
        return u.repo + ":" + u.path + ":" + u.symbolPath;
    }

    private static String encode(String s, String reserved) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (reserved.indexOf(c) >= 0) {
                out.append('%').append(String.format("%02X", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String decode(String s) {
        if (s.indexOf('%') < 0) {
            return s;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int hex = c == '%' ? hexAt(s, i + 1) : -1;
            if (hex >= 0) {
                bytes.write(hex);
                i += 2;
                continue;
            }
            flush(bytes, out);
            out.append(c);
        }
        flush(bytes, out);
        return out.toString();
    }

    private static int hexAt(String s, int i) {
        if (i + 1 >= s.length()) {
            return -1;
        }
        int hi = Character.digit(s.charAt(i), 16);
        int lo = Character.digit(s.charAt(i + 1), 16);
        return hi < 0 || lo < 0 ? -1 : hi * 16 + lo;
    }

    private static void flush(ByteArrayOutputStream bytes, StringBuilder out) {
        if (bytes.size() > 0) {
            out.append(bytes.toString(StandardCharsets.UTF_8));
            bytes.reset();
        }
    }
}
