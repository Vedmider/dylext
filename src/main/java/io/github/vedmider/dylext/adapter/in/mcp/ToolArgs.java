package io.github.vedmider.dylext.adapter.in.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.Session;
import io.github.vedmider.dylext.domain.model.SessionEntry;
import io.github.vedmider.dylext.domain.model.SymbolSignal;
import java.util.ArrayList;
import java.util.List;

/** Argument parsing shared by the tool handlers; a bad argument is an {@link IllegalArgumentException}. */
final class ToolArgs {

    static final int MAX_FANOUT = 50;

    private ToolArgs() {}

    static String req(JsonNode args, String field) {
        JsonNode v = args.get(field);
        if (v == null || v.isNull() || v.asText().isBlank()) {
            throw new IllegalArgumentException("missing required argument: " + field);
        }
        return v.asText();
    }

    static int clampTopK(JsonNode args, int fallback) {
        return clamp(args.path("topK").asInt(fallback), fallback);
    }

    static int clampLimit(JsonNode args, int fallback) {
        return clamp(args.path("limit").asInt(fallback), fallback);
    }

    private static int clamp(int requested, int fallback) {
        if (requested <= 0) {
            return fallback;
        }
        return Math.min(requested, MAX_FANOUT);
    }

    static Verbosity verbosity(JsonNode args) {
        return Verbosity.fromWire(args.path("verbosity").asText(null));
    }

    static String sarifOf(JsonNode args) {
        JsonNode s = args.path("sarif");
        return s.isMissingNode() || s.isNull() ? null : s.isTextual() ? s.asText() : s.toString();
    }

    static boolean executionMode(JsonNode args) {
        String m = args.path("executionMode").asText("fast");
        if (!m.equals("fast") && !m.equals("extended")) {
            throw new IllegalArgumentException("executionMode must be fast or extended, was: " + m);
        }
        return m.equals("extended");
    }

    static List<String> stringList(JsonNode args, String field) {
        JsonNode arr = args.path(field);
        if (arr.isMissingNode() || arr.isNull()) {
            return List.of();
        }
        if (!arr.isArray()) {
            throw new IllegalArgumentException(field + " must be an array of strings");
        }
        List<String> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return out;
    }

    static List<Finding> parseFindings(JsonNode args) {
        JsonNode arr = args.path("findings");
        if (arr.isMissingNode() || arr.isNull()) {
            return List.of();
        }
        if (!arr.isArray()) {
            throw new IllegalArgumentException("findings must be an array");
        }
        List<Finding> out = new ArrayList<>();
        for (JsonNode f : arr) {
            out.add(new Finding(null, f.path("ruleId").asText(null),
                    f.path("severity").asText(null), f.path("path").asText(null), f.path("startLine").asInt(0),
                    f.path("endLine").asInt(0), f.path("side").asText(null), f.path("symbolId").asText(null),
                    f.path("message").asText(null), null, null, f.path("confidence").asDouble(0)));
        }
        return out;
    }

    static List<String> parseEvidenceIds(JsonNode args) {
        JsonNode arr = args.get("evidenceIds");
        if (arr == null || !arr.isArray()) {
            throw new IllegalArgumentException("missing required argument: evidenceIds (array)");
        }
        List<String> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return out;
    }

    static List<SymbolSignal> parseSignals(JsonNode args) {
        JsonNode arr = args.get("signals");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw new IllegalArgumentException("missing required argument: signals (non-empty array)");
        }
        List<SymbolSignal> out = new ArrayList<>();
        for (JsonNode n : arr) {
            String id = n.path("symbolId").asText(null);
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("each signal needs a symbolId");
            }
            out.add(SymbolSignal.of(id, n.path("coverage").asDouble(0.0), n.path("callFrequency").asDouble(0.0)));
        }
        return out;
    }

    static Session.Status parseStatus(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        return Session.Status.valueOf(s.toUpperCase());
    }

    static SessionEntry parseFact(JsonNode args) {
        return SessionEntry.fact(args.path("repo").asText(null), args.path("file").asText(null),
                args.path("symbol").asText(null), req(args, "what"), args.path("branch").asText(null));
    }

    static List<SessionEntry> parseEntries(JsonNode args) {
        JsonNode arr = args.get("entries");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw new IllegalArgumentException("missing required argument: entries (non-empty array)");
        }
        List<SessionEntry> out = new ArrayList<>();
        for (JsonNode n : arr) {
            out.add(decisionEntry(n));
        }
        return out;
    }

    private static SessionEntry decisionEntry(JsonNode n) {
        String what = n.path("what").asText("");
        if (what.isBlank()) {
            throw new IllegalArgumentException("each committed entry requires 'what'");
        }
        return new SessionEntry(parseType(n.path("type").asText(null)), what, n.path("why").asText(null),
                n.path("repo").asText(null), n.path("file").asText(null),
                n.path("symbol").asText(null), null, n.path("branch").asText(null));
    }

    private static SessionEntry.Type parseType(String s) {
        if (s == null || s.isBlank()) {
            return SessionEntry.Type.DECISION;
        }
        return SessionEntry.Type.valueOf(s.toUpperCase());
    }
}
