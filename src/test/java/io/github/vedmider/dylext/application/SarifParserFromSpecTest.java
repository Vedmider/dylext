package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S4.4-sarif-diagnostics.md: SARIF results to candidate findings. */
class SarifParserFromSpecTest {

    private static final String LOG = """
            {"version":"2.1.0","runs":[{"tool":{"driver":{"name":"Semgrep"}},"results":[
              {"ruleId":"java.lang.security.x","level":"error","message":{"text":"bad"},
               "locations":[{"physicalLocation":{"artifactLocation":{"uri":"src/A.java"},
                 "region":{"startLine":3,"endLine":4}}}]},
              {"ruleId":"w","message":{"text":"warn"},
               "locations":[{"physicalLocation":{"artifactLocation":{"uri":"file:///repo/root/src/B.java"},
                 "region":{"startLine":7}}}]},
              {"ruleId":"n","level":"note","message":{"text":"outside"},
               "locations":[{"physicalLocation":{"artifactLocation":{"uri":"file:///elsewhere/C.java"},
                 "region":{"startLine":1}}}]},
              {"level":"none","message":{"text":"no location"}}
            ]}]}
            """;

    @Test
    void resultsBecomeToolPrefixedCandidatesWithMappedSeverityAndRepoRelativePaths() {
        List<SarifParser.Result> r = SarifParser.parse(LOG, "/repo/root");

        assertThat(r).extracting(SarifParser.Result::tool).containsOnly("semgrep");
        assertThat(r).extracting(x -> x.finding().ruleId())
                .containsExactly("semgrep:java.lang.security.x", "semgrep:w", "semgrep:n", "semgrep:unknown");
        assertThat(r).extracting(x -> x.finding().severity()).containsExactly("high", "medium", "low", "info");
        assertThat(r.get(0).finding().path()).isEqualTo("src/A.java");
        assertThat(r.get(0).finding().startLine()).isEqualTo(3);
        assertThat(r.get(0).finding().endLine()).isEqualTo(4);
        assertThat(r.get(0).finding().message()).isEqualTo("bad");
        assertThat(r.get(1).finding().path()).isEqualTo("src/B.java");
        assertThat(r.get(1).finding().endLine()).isEqualTo(7);
        assertThat(r.get(2).finding().path()).isNull();
        assertThat(r.get(3).finding().path()).isNull();
    }

    @Test
    void invalidSarifIsAnInvalidArgument() {
        assertThatThrownBy(() -> SarifParser.parse("{not json", "/r")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SarifParser.parse("{\"version\":\"2.1.0\"}", "/r"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void suppressedAndUnchangedResultsAreNotNew() {
        String log = "{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"t\"}},\"results\":["
                + "{\"ruleId\":\"new\",\"message\":{\"text\":\"n\"}},"
                + "{\"ruleId\":\"sup\",\"message\":{\"text\":\"s\"},\"suppressions\":[{\"kind\":\"inSource\"}]},"
                + "{\"ruleId\":\"rej\",\"message\":{\"text\":\"r\"},"
                + "\"suppressions\":[{\"kind\":\"external\",\"status\":\"rejected\"}]},"
                + "{\"ruleId\":\"old\",\"message\":{\"text\":\"o\"},\"baselineState\":\"unchanged\"},"
                + "{\"ruleId\":\"upd\",\"message\":{\"text\":\"u\"},\"baselineState\":\"updated\"}]}]}";

        assertThat(SarifParser.parse(log, "/r")).extracting(x -> x.finding().ruleId())
                .containsExactly("t:new", "t:rej", "t:upd");
    }
}
