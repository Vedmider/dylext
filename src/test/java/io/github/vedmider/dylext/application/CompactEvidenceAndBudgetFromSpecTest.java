package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.PrepareContextPayload;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Authored from specs/S1.11-compact-evidence-and-budget.md, not from any implementation. */
class CompactEvidenceAndBudgetFromSpecTest {

    private static final String TARGET = "r:t.java:p.T#hit()";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Tokenizer tokenizer = text -> (int) Math.ceil(text.length() / 4.0);

    private final RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
    private final ImpactUseCase impact = mock(ImpactUseCase.class);
    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private final AnalysisStore store = mock(AnalysisStore.class);
    private final AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();

    @BeforeEach
    void setup() {
        org.mockito.Mockito.lenient().when(impact.workflowImpact(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(i -> i.getArgument(2) == null ? impact.impactOf(i.getArgument(0), i.getArgument(1))
                        : impact.impactOf(i.getArgument(0), i.getArgument(1), i.getArgument(2)));
        org.mockito.Mockito.lenient().when(retrieve.evidenceDigests(org.mockito.ArgumentMatchers.anyList()))
                .thenAnswer(i -> RetrieveUseCase.eachDigest(retrieve, i.getArgument(0)));
        org.mockito.Mockito.lenient().when(retrieve.evidenceStubs(org.mockito.ArgumentMatchers.anyList()))
                .thenAnswer(i -> RetrieveUseCase.eachStub(retrieve, i.getArgument(0)));
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "0123456789abcdef0123456789abcdef01234567"));
        digestOf(TARGET, "void hit()");
    }

    @AfterEach
    void close() {
        orchestrator.close();
    }

    private AnalyzeImpactService analyzer(double ceiling) {
        return new AnalyzeImpactService(retrieve, impact, catalog, store, tokenizer, orchestrator, WorkflowContext.none(),
                Duration.ofSeconds(5), Duration.ofHours(1), 1000, ceiling);
    }

    private PrepareImplementationContextService preparer() {
        return new PrepareImplementationContextService(retrieve, impact, catalog, store, tokenizer,
                orchestrator, WorkflowContext.none(), () -> null, () -> null, Duration.ofSeconds(5), Duration.ofHours(1), 1000, 1.0);
    }

    private void digestOf(String id, String sig) {
        int a = id.indexOf(':');
        int b = id.indexOf(':', a + 1);
        Symbol s = new Symbol(id, id.substring(0, a), id.substring(a + 1, b), "java", SymbolKind.METHOD, "n",
                id.substring(b + 1), sig, "", 3, 9, List.of(), "h");
        when(retrieve.getDigest(id)).thenReturn(
                new Digest(s, new Skeleton(id, "h", sig + "\nimports x\ncalls y", 2), Optional.empty()));
    }

    private List<String> callers(int n) {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            String id = "r:src/main/c" + i + ".java:io.acme.Caller" + i + "#run(String)";
            digestOf(id, "public void run(String s)");
            ids.add(id);
        }
        return ids;
    }

    private void impactIs(List<String> callers, List<String> tests) {
        when(impact.impactOf(TARGET, 0)).thenReturn(new Impact(TARGET, callers, tests));
    }

    private static JsonNode json(AnalysisEnvelope e) throws Exception {
        return JSON.readTree(JSON.writeValueAsString(e));
    }

    @Test
    void defaultCompactRowsHaveExactlyTheFiveCompactFields() throws Exception {
        impactIs(callers(2), List.of());
        JsonNode row = json(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT)).at("/payload/evidence/0");
        assertThat(row.fieldNames()).toIterable().containsExactlyInAnyOrder("id", "cat", "sym", "at", "sig");
    }

    @Test
    void testRowsOmitSigAndCompactPayloadOmitsTheTarget() throws Exception {
        List<String> cs = callers(1);
        impactIs(List.of(), cs);
        JsonNode compact = json(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT));
        assertThat(compact.at("/payload/evidence/0").fieldNames()).toIterable()
                .containsExactlyInAnyOrder("id", "cat", "sym", "at");
        assertThat(compact.at("/payload").has("target")).isFalse();
        assertThat(json(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.FULL)).at("/payload").has("target")).isTrue();
    }

    @Test
    void symHasNoPackageAndAtIsPathWithLines() throws Exception {
        impactIs(callers(1), List.of());
        JsonNode row = json(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT)).at("/payload/evidence/0");
        assertThat(row.get("sym").asText()).isEqualTo("Caller1#run(String)");
        assertThat(row.get("at").asText()).isEqualTo("src/main/c1.java:3-9");
        assertThat(row.get("sig").asText()).isEqualTo("public void run(String s)");
        assertThat(row.get("cat").asText()).isEqualTo("caller");
    }

    @Test
    void compactIsSmallerThanTheLeanFullRowsForTwentyRows() throws Exception {
        impactIs(callers(20), List.of());
        int compact = JSON.writeValueAsString(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT)).length();
        int full = JSON.writeValueAsString(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.FULL)).length();
        assertThat(compact).isLessThan(full);
    }

    @Test
    void fullKeepsTheExistingEvidenceFields() {
        impactIs(callers(1), List.of());
        AnalysisEnvelope e = analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.FULL);
        Evidence ev = ((AnalyzeImpactPayload) e.payload()).fullEvidence().get(0);
        assertThat(ev.revision()).startsWith("0123456789");
        assertThat(ev.subjectUri()).startsWith("repo://r/");
    }

    @Test
    void aCallerThatIsAlsoATestIsReportedOnceAsTestRef() throws Exception {
        List<String> cs = callers(2);
        impactIs(cs, List.of(cs.get(0)));
        JsonNode rows = json(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT)).at("/payload/evidence");
        List<String> cats = new ArrayList<>();
        rows.forEach(r -> cats.add(r.get("sym").asText() + "=" + r.get("cat").asText()));
        assertThat(cats).containsExactlyInAnyOrder("Caller2#run(String)=caller", "Caller1#run(String)=test_ref");
    }

    @Test
    void budgetIncludesOnlyTheRowsThatFitAndListsTheRestAsOmitted() throws Exception {
        impactIs(callers(10), List.of());
        AnalysisEnvelope all = analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT);
        int budget = all.tokensUsed() / 2;

        AnalysisEnvelope e = analyzer(1.0).analyze(TARGET, 20, budget, Verbosity.COMPACT);

        int included = json(e).at("/payload/evidence").size();
        assertThat(included).isBetween(1, 9);
        assertThat(e.tokensUsed()).isLessThanOrEqualTo(budget);
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        int omittedIds = e.omitted().stream().mapToInt(o -> o.evidenceIds().size()).sum();
        assertThat(included + omittedIds).isEqualTo(10);
    }

    @Test
    void budgetBelowTheEmptyResponseIsBudgetExceeded() {
        impactIs(callers(3), List.of());
        assertThatThrownBy(() -> analyzer(1.0).analyze(TARGET, 20, 1, Verbosity.COMPACT))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode())
                        .isEqualTo(ErrorCode.BUDGET_EXCEEDED));
    }

    @Test
    void tokensUsedMatchesTheSerializedEnvelopeWithinThreeTokens() throws Exception {
        impactIs(callers(6), List.of());
        AnalysisEnvelope e = analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT);
        int measured = tokenizer.count(JSON.writeValueAsString(e));
        assertThat(Math.abs(measured - e.tokensUsed())).isLessThanOrEqualTo(3);
    }

    @Test
    void overheadCeilingZeroFlagsMetadataHeavyAndOneDoesNot() {
        impactIs(callers(3), List.of());
        assertThat(analyzer(0.0).analyze(TARGET, 20, 0, Verbosity.COMPACT).limitations())
                .contains(Limitation.METADATA_HEAVY);
        assertThat(analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT).limitations())
                .doesNotContain(Limitation.METADATA_HEAVY);
    }

    @Test
    void persistedEvidenceIsFullEvenWhenTheResponseIsCompact() {
        impactIs(callers(2), List.of());
        analyzer(1.0).analyze(TARGET, 20, 0, Verbosity.COMPACT);
        ArgumentCaptor<AnalysisResult> saved = ArgumentCaptor.forClass(AnalysisResult.class);
        verify(store).save(saved.capture());
        Evidence ev = saved.getValue().evidence().get(0);
        assertThat(ev.revision()).startsWith("0123456789");
        assertThat(ev.content()).contains("imports x");
    }

    @Test
    void prepareImplementationContextHonoursCompactAndFull() throws Exception {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(
                List.of(new SymbolDigest(TARGET, "METHOD", "hit", "void hit()", "", 1, 5)));
        List<String> cs = callers(1);
        when(impact.impactOf(eq(TARGET), anyInt())).thenReturn(new Impact(TARGET, cs, List.of()));

        JsonNode compact = json(preparer().prepare("r", "q", 5, 0, Verbosity.COMPACT)).at("/payload/evidence/0");
        AnalysisEnvelope full = preparer().prepare("r", "q", 5, 0, Verbosity.FULL);

        assertThat(compact.fieldNames()).toIterable().containsExactlyInAnyOrder("id", "cat", "sym", "at", "sig");
        assertThat(((PrepareContextPayload) full.payload()).fullEvidence().get(0).revision())
                .startsWith("0123456789");
    }

    @Test
    void unknownVerbosityIsRejected() {
        assertThatThrownBy(() -> Verbosity.fromWire("loud")).isInstanceOf(IllegalArgumentException.class);
        assertThat(Verbosity.fromWire(null)).isEqualTo(Verbosity.COMPACT);
        assertThat(Verbosity.fromWire("full")).isEqualTo(Verbosity.FULL);
    }
}
