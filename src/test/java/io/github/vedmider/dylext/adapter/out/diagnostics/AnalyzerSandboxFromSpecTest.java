package io.github.vedmider.dylext.adapter.out.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** S5.32 UC-G32.7: an analyzer runs with an allow-listed environment, in the checkout, under a timeout. */
class AnalyzerSandboxFromSpecTest {

    private static final List<String> PRINT_ENV = List.of("sh", "-c",
            "printf '{\"pwd\":\"%s\",\"path\":\"%s\",\"db\":\"%s\",\"token\":\"%s\",\"extra\":\"%s\"}' "
                    + "\"$(pwd)\" \"${PATH:+set}\" \"$DB_PASSWORD\" \"$DYLEXT_MCP_HTTP_TOKEN\" \"$SEMGREP_APP_TOKEN\"");

    private static final Map<String, String> PARENT = Map.of("PATH", System.getenv("PATH"),
            "DB_PASSWORD", "hunter2", "DYLEXT_MCP_HTTP_TOKEN", "t0ken", "SEMGREP_APP_TOKEN", "sg");

    @Test
    void secretsOfTheServerProcessAreNotInheritedButAllowListedVariablesAre(@TempDir Path root) throws Exception {
        CommandDiagnostics d = new CommandDiagnostics("default", PRINT_ENV, Duration.ofSeconds(5), null,
                CommandDiagnostics.sandboxEnv(PARENT, Set.of()));
        DiagnosticsPort.Run r = d.run(root.toString(), List.of(), "k1", Duration.ofSeconds(5));
        assertThat(r.status()).isEqualTo(DiagnosticsPort.Status.DONE);
        assertThat(r.sarif()).contains("\"path\":\"set\"", "\"db\":\"\"", "\"token\":\"\"", "\"extra\":\"\"")
                .contains("\"pwd\":\"" + root.toRealPath() + "\"");
    }

    @Test
    void anOperatorCanAllowListMoreVariables(@TempDir Path root) throws Exception {
        CommandDiagnostics d = new CommandDiagnostics("default", PRINT_ENV, Duration.ofSeconds(5), null,
                CommandDiagnostics.sandboxEnv(PARENT, Set.of("SEMGREP_APP_TOKEN")));
        assertThat(d.run(root.toString(), List.of(), "k2", Duration.ofSeconds(5)).sarif())
                .contains("\"extra\":\"sg\"", "\"db\":\"\"");
    }
}
