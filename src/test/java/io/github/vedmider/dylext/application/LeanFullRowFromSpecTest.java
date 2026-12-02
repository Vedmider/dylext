package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import org.junit.jupiter.api.Test;

/** F-039: a full-verbosity row carries what and where, and repeats nothing the envelope already says. */
class LeanFullRowFromSpecTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REV = "abc1234abc1234abc1234abc1234abc1234abc12";

    private static Evidence ev(String revision, String provider, Freshness freshness) {
        return new Evidence("e1", EvidenceCategory.CALLER, "repo://r/src/A.java#p.A#m()", "src/A.java", 3, 9,
                revision, provider, freshness, "void m() { b(); }", 7, true);
    }

    @Test
    void aRowAtTheEnvelopesRevisionHasOnlyIdCategoryUriLinesAndContent() throws Exception {
        JsonNode row = JSON.valueToTree(EvidenceView.row(ev(REV, "dylext_ast", Freshness.VERIFIED), Verbosity.FULL, REV));

        // CORRECTED by S1.11c: the lean row is now positional [id, cat, uri, lines, content]
        assertThat(row.isArray()).isTrue();
        assertThat(row).hasSize(5);
        assertThat(row.get(3).asText()).isEqualTo("3-9");
        assertThat(row.get(4).asText()).isEqualTo("void m() { b(); }");
    }

    @Test
    void aRowThatDiffersFromTheEnvelopeSaysHowAndTheFullRecordIsStillAvailable() throws Exception {
        Evidence e = ev("other", "lsp", Freshness.POTENTIALLY_STALE);
        Object row = EvidenceView.row(e, Verbosity.FULL, REV);
        JsonNode json = JSON.valueToTree(row);

        JsonNode deviations = json.get(5);
        assertThat(deviations.get("revision").asText()).isEqualTo("other");
        assertThat(deviations.get("provider").asText()).isEqualTo("lsp");
        assertThat(deviations.get("freshness").asText()).isEqualTo(JSON.valueToTree(Freshness.POTENTIALLY_STALE).asText());
        assertThat(EvidenceView.unwrap(row)).isEqualTo(e);
    }
}
