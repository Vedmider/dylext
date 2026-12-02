package io.github.vedmider.dylext.adapter.out.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort.Run;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort.Status;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Authored from specs/S4.4-sarif-diagnostics.md: deadline, background completion, cache, failures. */
class CommandDiagnosticsFromSpecTest {

    private static final String SARIF = "{\"version\":\"2.1.0\",\"runs\":[]}";

    @TempDir
    Path dir;

    private CommandDiagnostics sh(String script) throws Exception {
        Files.writeString(dir.resolve("out.sarif"), SARIF);
        return new CommandDiagnostics(List.of("sh", "-c", script), Duration.ofSeconds(5));
    }

    private int runs() throws Exception {
        Path p = dir.resolve("runs");
        return Files.exists(p) ? Files.readAllLines(p).size() : 0;
    }

    @Test
    void aFastCommandReturnsItsSarifAndFilesAreExpanded() throws Exception {
        CommandDiagnostics d = sh("echo \"$@\" > args; cat out.sarif");
        Run r = new CommandDiagnostics(List.of("sh", "-c", "echo \"$@\" > args; cat out.sarif", "sh", "{files}"),
                Duration.ofSeconds(5)).run(dir.toString(), List.of("a.java", "b.java"), "k1", Duration.ofSeconds(5));

        assertThat(r.status()).isEqualTo(Status.DONE);
        assertThat(r.sarif()).isEqualTo(SARIF);
        assertThat(Files.readString(dir.resolve("args")).strip()).isEqualTo("a.java b.java");
        assertThat(d.deadline()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void aSlowCommandIsRunningAtTheDeadlineThenServedFromTheCacheWithoutARerun() throws Exception {
        CommandDiagnostics d = sh("echo x >> runs; sleep 1; cat out.sarif");

        long t0 = System.nanoTime();
        Run first = d.run(dir.toString(), List.of(), "k2", Duration.ofMillis(200));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(first.status()).isEqualTo(Status.RUNNING);
        assertThat(ms).isLessThan(900);

        Run later = d.run(dir.toString(), List.of(), "k2", Duration.ofSeconds(5));
        assertThat(later.status()).isEqualTo(Status.DONE);
        assertThat(later.sarif()).isEqualTo(SARIF);
        assertThat(d.run(dir.toString(), List.of(), "k2", Duration.ofSeconds(5)).status()).isEqualTo(Status.DONE);
        assertThat(runs()).isEqualTo(1);
    }

    @Test
    void aFailingCommandAndAMissingCommandAreReportedNotThrown() throws Exception {
        Run failed = sh("echo boom >&2; exit 3").run(dir.toString(), List.of(), "k3", Duration.ofSeconds(5));
        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(failed.reason()).contains("exit 3");

        Run none = new CommandDiagnostics(List.of(), Duration.ofSeconds(5))
                .run(dir.toString(), List.of(), "k4", Duration.ofSeconds(5));
        assertThat(none.status()).isEqualTo(Status.NONE);
        assertThat(none.reason()).isEqualTo("no analyzer configured");
    }
}
