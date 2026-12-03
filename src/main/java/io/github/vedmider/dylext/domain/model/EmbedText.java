package io.github.vedmider.dylext.domain.model;

import java.util.Locale;

/** The text a symbol is embedded with, and its key (specs/S5.11b). */
public final class EmbedText {

    static final int MAX_CHARS = 2000;

    private EmbedText() {
    }

    public static String of(String kind, String name, String signature, String docFirstLine, String filePath) {
        StringBuilder sb = new StringBuilder();
        sb.append(kind == null ? "" : kind.toLowerCase(Locale.ROOT)).append(' ').append(words(name)).append('\n');
        sb.append(signature == null ? "" : signature.strip()).append('\n');
        if (docFirstLine != null && !docFirstLine.isBlank()) {
            sb.append(docFirstLine.strip()).append('\n');
        }
        sb.append(filePath == null ? "" : filePath);
        return sb.length() <= MAX_CHARS ? sb.toString() : sb.substring(0, MAX_CHARS);
    }

    public static String of(Symbol s) {
        return of(s.kind().name(), s.name(), s.signature(), s.docFirstLine(), s.filePath());
    }

    /** Null for module symbols: they are never embedded. */
    public static String keyOf(Symbol s) {
        return s.kind() == SymbolKind.MODULE ? null : Hashing.sha256(of(s));
    }

    public static String key(String text) {
        return Hashing.sha256(text);
    }

    static String words(String name) {
        if (name == null) {
            return "";
        }
        return name.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2")
                .replace('_', ' ').toLowerCase(Locale.ROOT) + (name.isEmpty() ? "" : " (" + name + ")");
    }
}
