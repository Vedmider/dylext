package io.github.vedmider.dylext.adapter.out.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsCacheStore;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort.Run;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort.Status;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Authored from specs/S5.23-diagnostics-limits.md, not from any implementation. */
class DiagnosticsLimitsFromSpecTest {

    @TempDir
    Path dir;

    private static String sarif(String tool) {
        return "{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"" + tool + "\"}},\"results\":[]}]}";
    }

    /** In-memory stand-in for the persisted cache (the store itself is covered by an IT). */
    static final class MemoryCache implements DiagnosticsCacheStore {
        final Map<String, String> rows = new ConcurrentHashMap<>();

        @Override
        public Optional<String> find(String key) {
            return Optional.ofNullable(rows.get(key));
        }

        @Override
        public void save(String key, String sarif) {
            rows.put(key, sarif);
        }
    }

    @Test
    void twoAnalyzersBothRunAndTheirRunsAreMerged() throws Exception {
        Files.writeString(dir.resolve("a.sarif"), sarif("alpha"));
        Files.writeString(dir.resolve("b.sarif"), sarif("beta"));
        Map<String, List<String>> analyzers = new LinkedHashMap<>();
        analyzers.put("alpha", List.of("sh", "-c", "cat a.sarif"));
        analyzers.put("beta", List.of("sh", "-c", "cat b.sarif"));

        Run r = CompositeDiagnostics.of(analyzers, Duration.ofSeconds(5), null)
                .run(dir.toString(), List.of(), "cs1", Duration.ofSeconds(5));

        assertThat(r.status()).isEqualTo(Status.DONE);
        JsonNode runs = new ObjectMapper().readTree(r.sarif()).path("runs");
        assertThat(runs).hasSize(2);
        assertThat(runs.findValuesAsText("name")).containsExactlyInAnyOrder("alpha", "beta");
    }

    @Test
    void aFailingAnalyzerReportsItsFirstStderrLineRedactedAndCapped() {
        Run r = new CommandDiagnostics(List.of("sh", "-c",
                "echo '' >&2; echo 'boom: cannot reach registry token=abcd1234secret' >&2; exit 3"),
                Duration.ofSeconds(5)).run(dir.toString(), List.of(), "k", Duration.ofSeconds(5));

        assertThat(r.status()).isEqualTo(Status.FAILED);
        assertThat(r.reason()).contains("boom: cannot reach registry").doesNotContain("abcd1234secret");
        assertThat(r.reason().length()).isLessThanOrEqualTo(300);
    }

    @Test
    void aConfigChangeMissesTheCacheAndARestartHitsIt() throws Exception {
        Files.writeString(dir.resolve("a.sarif"), sarif("alpha"));
        MemoryCache cache = new MemoryCache();
        List<String> cmd = List.of("sh", "-c", "echo x >> runs; cat a.sarif");
        Map<String, List<String>> one = Map.of("alpha", cmd);

        CompositeDiagnostics.of(one, Duration.ofSeconds(5), cache).run(dir.toString(), List.of(), "cs1",
                Duration.ofSeconds(5));
        CompositeDiagnostics.of(one, Duration.ofSeconds(5), cache).run(dir.toString(), List.of(), "cs1",
                Duration.ofSeconds(5));
        assertThat(Files.readAllLines(dir.resolve("runs"))).as("a restarted instance hits the stored result").hasSize(1);

        Map<String, List<String>> changed = Map.of("alpha", List.of("sh", "-c", "echo x >> runs; cat a.sarif; true"));
        CompositeDiagnostics.of(changed, Duration.ofSeconds(5), cache).run(dir.toString(), List.of(), "cs1",
                Duration.ofSeconds(5));
        assertThat(Files.readAllLines(dir.resolve("runs"))).as("a changed command misses").hasSize(2);
    }
}
