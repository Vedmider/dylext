package io.github.vedmider.dylext.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.Finding;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** SARIF 2.1.0 results to candidate findings (S4.4). */
final class SarifParser {

    private static final ObjectMapper JSON = new ObjectMapper();

    record Result(String tool, Finding finding) {
    }

    private SarifParser() {
    }

    static List<Result> parse(String sarif, String root) {
        JsonNode log;
        try {
            log = JSON.readTree(sarif);
        } catch (Exception e) {
            throw new IllegalArgumentException("sarif is not valid JSON: " + e.getMessage());
        }
        if (log == null || !log.path("runs").isArray()) {
            throw new IllegalArgumentException("sarif must be a SARIF 2.1.0 log with a runs array");
        }
        List<Result> out = new ArrayList<>();
        for (JsonNode run : log.path("runs")) {
            String tool = run.path("tool").path("driver").path("name").asText("sarif").toLowerCase(Locale.ROOT);
            for (JsonNode r : run.path("results")) {
                if (notNew(r)) {
                    continue;   // S5.23: suppressed or already in the baseline
                }
                JsonNode loc = r.path("locations").path(0).path("physicalLocation");
                String path = relative(loc.path("artifactLocation").path("uri").asText(null), root);
                int start = loc.path("region").path("startLine").asInt(0);
                int end = loc.path("region").path("endLine").asInt(start);
                out.add(new Result(tool, new Finding(null, tool + ":" + r.path("ruleId").asText("unknown"),
                        severity(r.path("level").asText("warning")), path, start, end, "new", null,
                        r.path("message").path("text").asText(""), null, null, 0.8)));
            }
        }
        return out;
    }

    private static boolean notNew(JsonNode r) {
        String baseline = r.path("baselineState").asText("");
        if (baseline.equals("unchanged") || baseline.equals("absent")) {
            return true;
        }
        for (JsonNode sup : r.path("suppressions")) {
            if (!"rejected".equals(sup.path("status").asText(""))) {
                return true;
            }
        }
        return false;
    }

    private static String severity(String level) {
        return switch (level.toLowerCase(Locale.ROOT)) {
            case "error" -> "high";
            case "note" -> "low";
            case "none" -> "info";
            default -> "medium";
        };
    }

    private static String relative(String uri, String root) {
        if (uri == null || uri.isBlank()) {
            return null;
        }
        if (!uri.startsWith("file:")) {
            return uri.startsWith("/") ? null : uri;
        }
        try {
            Path file = Path.of(URI.create(uri)).normalize();
            Path base = Path.of(root).toAbsolutePath().normalize();
            return file.startsWith(base) ? base.relativize(file).toString().replace('\\', '/') : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
