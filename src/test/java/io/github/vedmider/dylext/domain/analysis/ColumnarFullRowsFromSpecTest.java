package io.github.vedmider.dylext.domain.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.11c-columnar-full-rows.md. */
class ColumnarFullRowsFromSpecTest {

    private final ObjectMapper json = new ObjectMapper();

    private static Evidence ev(String id, String revision) {
        return new Evidence(id, EvidenceCategory.CALLER, "repo://r/A.java#A#a()", "A.java", 3, 9, revision,
                "dylext_ast", Freshness.VERIFIED, "void a()", 2, true);
    }

    @Test
    void fullRowsArePositionalArraysUnderOneColumnsHeader() throws Exception {
        AnalyzeImpactPayload p = new AnalyzeImpactPayload("repo://r/T.java#T",
                List.of(FullEvidenceRow.of(ev("e1", "rev1"), "rev1"), FullEvidenceRow.of(ev("e2", "old"), "rev1")),
                null, false, null);
        String text = json.writeValueAsString(p);
        JsonNode n = json.readTree(text);

        assertThat(json.convertValue(n.get("columns"), List.class))
                .containsExactly("id", "cat", "uri", "lines", "content", "deviations");
        assertThat(text.indexOf("\"columns\"")).isLessThan(text.indexOf("\"evidence\""));
        JsonNode first = n.get("evidence").get(0);
        assertThat(first.isArray()).isTrue();
        assertThat(first).hasSize(5);
        assertThat(first.get(0).asText()).isEqualTo("e1");
        assertThat(first.get(1).asText()).isEqualTo("caller");
        assertThat(first.get(2).asText()).isEqualTo("repo://r/A.java#A#a()");
        assertThat(first.get(3).asText()).isEqualTo("3-9");
        assertThat(first.get(4).asText()).isEqualTo("void a()");
        JsonNode second = n.get("evidence").get(1);
        assertThat(second).hasSize(6);
        assertThat(json.convertValue(second.get(5), java.util.Map.class)).containsOnlyKeys("revision")
                .containsEntry("revision", "old");
        assertThat(p.fullEvidence()).extracting(Evidence::evidenceId).containsExactly("e1", "e2");
    }

    @Test
    void compactPayloadsKeepObjectRowsAndHaveNoColumns() throws Exception {
        AnalyzeImpactPayload p = new AnalyzeImpactPayload(null,
                List.of(new CompactEvidence("e1", "caller", "A#a()", "A.java:3-9", "void a()")), null, false, null);
        JsonNode n = json.readTree(json.writeValueAsString(p));
        assertThat(n.has("columns")).isFalse();
        assertThat(n.get("evidence").get(0).isObject()).isTrue();
    }

    @Test
    void explainAndPreparePayloadsUseTheSameColumnarFullRows() throws Exception {
        Object row = FullEvidenceRow.of(ev("e1", "rev1"), "rev1");
        JsonNode prep = json.readTree(json.writeValueAsString(new PrepareContextPayload(List.of(), List.of(row))));
        assertThat(prep.has("columns")).isTrue();
        assertThat(prep.get("evidence").get(0).isArray()).isTrue();
        JsonNode expl = json.readTree(json.writeValueAsString(
                new ExplainSymbolPayload(null, 1, 0, 0, 0, List.of(row))));
        assertThat(expl.has("columns")).isTrue();
        assertThat(expl.get("evidence").get(0).isArray()).isTrue();
    }
}
