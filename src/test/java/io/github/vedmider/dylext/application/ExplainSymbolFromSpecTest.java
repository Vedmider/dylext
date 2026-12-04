package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Summary;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Authored from specs/S1.8-explain-symbol.md, not from any implementation. */
class ExplainSymbolFromSpecTest {

    private static final String TARGET = "r:t.java:p.T#hit()";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
    private final ImpactUseCase impact = mock(ImpactUseCase.class);
    private final DigestStore digests = mock(DigestStore.class);
    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private final AnalysisStore store = mock(AnalysisStore.class);
    private final AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();
    private ExplainSymbolService service;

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
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "abc1234abc1234"));
        service = new ExplainSymbolService(retrieve, impact, digests, catalog, store, text -> (text.length() + 3) / 4,
                orchestrator, WorkflowContext.none(), Duration.ofSeconds(5), Duration.ofHours(1), 1000, 1.0);
        digestOf(TARGET, "public void hit()", "does the hit", List.of("Other.m", "List.of"), Optional.empty());
    }

    @AfterEach
    void close() {
        orchestrator.close();
    }

    private void digestOf(String id, String sig, String doc, List<String> calls, Optional<Summary> summary) {
        int a = id.indexOf(':');
        int b = id.indexOf(':', a + 1);
        Symbol s = new Symbol(id, id.substring(0, a), id.substring(a + 1, b), "java", SymbolKind.METHOD, "hit",
                id.substring(b + 1), sig, doc, 3, 9, calls, "h");
        when(retrieve.getDigest(id)).thenReturn(new Digest(s, new Skeleton(id, "h", sig + "\nbody", 2), summary));
    }

    private List<String> ids(String prefix, int n) {
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            String id = "r:" + prefix + i + ".java:io.acme." + prefix + i + "#m()";
            digestOf(id, "void m()", "", List.of(), Optional.empty());
            out.add(id);
        }
        return out;
    }

    private void relations(List<String> callers, List<String> tests, List<String> callees) {
        when(impact.impactOf(TARGET, 0)).thenReturn(new Impact(TARGET, callers, tests));
        when(digests.calleesOf(TARGET)).thenReturn(callees);
    }

    private static JsonNode json(AnalysisEnvelope e) throws Exception {
        return JSON.readTree(JSON.writeValueAsString(e));
    }

    @Test
    void symbolFactsAreReturnedAndSummaryOnlyWhenPresent() throws Exception {
        relations(List.of(), List.of(), List.of());
        JsonNode sym = json(service.explain(TARGET, 10, 0, Verbosity.COMPACT)).at("/payload/symbol");
        assertThat(sym.get("kind").asText()).isEqualTo("METHOD");
        assertThat(sym.get("sig").asText()).isEqualTo("public void hit()");
        assertThat(sym.get("doc").asText()).isEqualTo("does the hit");
        assertThat(sym.get("at").asText()).isEqualTo("t.java:3-9");
        assertThat(sym.has("summary")).isFalse();

        digestOf(TARGET, "public void hit()", "does the hit", List.of(), Optional.of(new Summary(TARGET, "h", "agent note", 3)));
        assertThat(json(service.explain(TARGET, 10, 0, Verbosity.COMPACT)).at("/payload/symbol/summary").asText())
                .isEqualTo("agent note");
    }

    @Test
    void symbolLocationKeepsTheFullRepoRelativePath() throws Exception {
        String id = "r:src/main/deep/T.java:p.T#hit()";
        digestOf(id, "public void hit()", "", List.of(), Optional.empty());
        when(impact.impactOf(id, 0)).thenReturn(new Impact(id, List.of(), List.of()));
        when(digests.calleesOf(id)).thenReturn(List.of());
        assertThat(json(service.explain(id, 10, 0, Verbosity.COMPACT)).at("/payload/symbol/at").asText())
                .isEqualTo("src/main/deep/T.java:3-9");
    }

    @Test
    void callersTestsAndCalleesAreRowsInThatOrder() throws Exception {
        relations(ids("C", 2), ids("T", 1), ids("D", 1));
        AnalysisEnvelope e = service.explain(TARGET, 10, 0, Verbosity.COMPACT);
        List<String> cats = new ArrayList<>();
        json(e).at("/payload/evidence").forEach(r -> cats.add(r.get("id").asText() + ":" + r.get("cat").asText()));
        assertThat(cats).containsExactly("e1:caller", "e2:caller", "e3:test_ref", "e4:callee");
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
    }

    @Test
    void countsAreTrueTotalsEvenWhenRowsAreCappedAndOmittedIsDrillable() throws Exception {
        relations(ids("C", 5), List.of(), List.of());
        AnalysisEnvelope e = service.explain(TARGET, 2, 0, Verbosity.COMPACT);
        JsonNode p = json(e).at("/payload");
        assertThat(p.get("callers").asInt()).isEqualTo(5);
        assertThat(p.get("evidence")).hasSize(2);
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.omitted()).singleElement().satisfies(o -> assertThat(o.evidenceIds()).containsExactly("e3", "e4", "e5"));
        ArgumentCaptor<AnalysisResult> saved = ArgumentCaptor.forClass(AnalysisResult.class);
        verify(store).save(saved.capture());
        assertThat(saved.getValue().evidence()).hasSize(5);
        assertThat(saved.getValue().evidence().get(0).content()).contains("body");
    }

    @Test
    void aCallerThatIsAlsoATestIsReportedOnceAsTestRef() throws Exception {
        List<String> cs = ids("C", 2);
        relations(cs, List.of(cs.get(0)), List.of());
        List<String> cats = new ArrayList<>();
        json(service.explain(TARGET, 10, 0, Verbosity.COMPACT)).at("/payload/evidence")
                .forEach(r -> cats.add(r.get("cat").asText()));
        assertThat(cats).containsExactly("caller", "test_ref");
    }

    @Test
    void otherCallsAreTheCallTargetsThatDidNotResolveToARepoSymbol() throws Exception {
        relations(List.of(), List.of(), ids("D", 1));
        assertThat(json(service.explain(TARGET, 10, 0, Verbosity.COMPACT)).at("/payload/otherCalls").asInt())
                .isEqualTo(1);
        relations(List.of(), List.of(), ids("D", 3));
        assertThat(json(service.explain(TARGET, 10, 0, Verbosity.COMPACT)).at("/payload").has("otherCalls")).isFalse();
    }

    @Test
    void unknownSymbolAndUnindexedRepoAreInvalidScope() {
        when(retrieve.getDigest("r:x.java:X#y()")).thenThrow(new NoSuchElementException("unknown"));
        assertThatThrownBy(() -> service.explain("r:x.java:X#y()", 10, 0, Verbosity.COMPACT))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode()).isEqualTo(ErrorCode.INVALID_SCOPE));
        when(catalog.epochFor("ghost")).thenReturn(EpochRef.committed("ghost", null));
        assertThatThrownBy(() -> service.explain("ghost:a.java:A#m()", 10, 0, Verbosity.COMPACT))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode()).isEqualTo(ErrorCode.INVALID_SCOPE));
    }

    @Test
    void budgetFitsTheWholeResponseAndTooSmallIsBudgetExceeded() throws Exception {
        relations(ids("C", 10), List.of(), List.of());
        int full = service.explain(TARGET, 50, 0, Verbosity.COMPACT).tokensUsed();
        AnalysisEnvelope e = service.explain(TARGET, 50, full / 2, Verbosity.COMPACT);
        assertThat(e.tokensUsed()).isLessThanOrEqualTo(full / 2);
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThatThrownBy(() -> service.explain(TARGET, 50, 1, Verbosity.COMPACT))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode()).isEqualTo(ErrorCode.BUDGET_EXCEEDED));
    }

    @Test
    void aZeroLimitMeansTheDefaultOfTenRows() throws Exception {
        relations(ids("C", 15), List.of(), List.of());
        assertThat(json(service.explain(TARGET, 0, 0, Verbosity.COMPACT)).at("/payload/evidence")).hasSize(10);
    }

    @Test
    void persistedEvidenceCategoriesIncludeCallee() {
        relations(List.of(), List.of(), ids("D", 1));
        service.explain(TARGET, 10, 0, Verbosity.COMPACT);
        ArgumentCaptor<AnalysisResult> saved = ArgumentCaptor.forClass(AnalysisResult.class);
        verify(store).save(saved.capture());
        assertThat(saved.getValue().evidence()).extracting(Evidence::category).containsExactly(EvidenceCategory.CALLEE);
        assertThat(saved.getValue().workflow()).isEqualTo("explain_symbol");
    }
}
