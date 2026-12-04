package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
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
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Authored from specs/S1.12-analysis-metrics.md, not from any implementation. */
class AnalysisMetricsWiringFromSpecTest {

    private static final String TARGET = "r:t.java:p.T#hit()";
    private final RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
    private final ImpactUseCase impact = mock(ImpactUseCase.class);
    private final DigestStore digests = mock(DigestStore.class);
    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private final AnalysisStore store = mock(AnalysisStore.class);
    private final AnalysisMetricsStore metrics = mock(AnalysisMetricsStore.class);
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
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "abc1234abc1234"));
        digestOf(TARGET);
        digestOf("r:c.java:p.C#m()");
        when(impact.impactOf(anyString(), anyInt())).thenReturn(new Impact(TARGET, List.of("r:c.java:p.C#m()"), List.of()));
        when(digests.calleesOf(anyString())).thenReturn(List.of());
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(List.of(new SymbolDigest(TARGET, "METHOD", "hit", "void hit()", "", 1, 5)));
    }

    @AfterEach
    void close() {
        orchestrator.close();
    }

    private void digestOf(String id) {
        int a = id.indexOf(':');
        int b = id.indexOf(':', a + 1);
        Symbol s = new Symbol(id, id.substring(0, a), id.substring(a + 1, b), "java", SymbolKind.METHOD, "n",
                id.substring(b + 1), "void m()", "", 3, 9, List.of(), "h");
        when(retrieve.getDigest(id)).thenReturn(new Digest(s, new Skeleton(id, "h", "void m()", 2), Optional.empty()));
    }

    private AnalyzeImpactService analyze() {
        return new AnalyzeImpactService(retrieve, impact, catalog, store, t -> (t.length() + 3) / 4,
                orchestrator, WorkflowContext.builder().metrics(metrics).build(), Duration.ofSeconds(5),
                Duration.ofHours(1), 1000, 1.0);
    }

    private PrepareImplementationContextService prepare() {
        return new PrepareImplementationContextService(retrieve, impact, catalog, store, t -> (t.length() + 3) / 4,
                orchestrator, WorkflowContext.builder().metrics(metrics).build(), () -> null, () -> null,
                Duration.ofSeconds(5), Duration.ofHours(1), 1000, 1.0);
    }

    private ExplainSymbolService explain() {
        return new ExplainSymbolService(retrieve, impact, digests, catalog, store, t -> (t.length() + 3) / 4,
                orchestrator, WorkflowContext.builder().metrics(metrics).build(), Duration.ofSeconds(5),
                Duration.ofHours(1), 1000, 1.0);
    }

    private AnalysisMetric recorded() {
        ArgumentCaptor<AnalysisMetric> c = ArgumentCaptor.forClass(AnalysisMetric.class);
        verify(metrics).record(c.capture());
        return c.getValue();
    }

    @Test
    void eachWorkflowRecordsOneMetricWithItsNameTokensAndRows() {
        var env = analyze().analyze(TARGET, 20, 0, Verbosity.COMPACT);
        AnalysisMetric m = recorded();
        assertThat(m.workflow()).isEqualTo("analyze_impact");
        assertThat(m.analysisId()).isEqualTo(env.analysisId());
        assertThat(m.tokensUsed()).isEqualTo(env.tokensUsed());
        assertThat(m.rowsIncluded()).isEqualTo(1);
        assertThat(m.contentTokens()).isPositive().isLessThan(m.tokensUsed());
    }

    @Test
    void prepareAndExplainRecordTheirOwnWorkflowNames() {
        prepare().prepare("r", "q", 5, 0, Verbosity.COMPACT);
        assertThat(recorded().workflow()).isEqualTo("prepare_implementation_context");
    }

    @Test
    void explainRecordsItsWorkflowName() {
        explain().explain(TARGET, 10, 0, Verbosity.COMPACT);
        assertThat(recorded().workflow()).isEqualTo("explain_symbol");
    }

    @Test
    void aFailingMetricsStoreNeverFailsTheWorkflow() {
        doThrow(new IllegalStateException("db")).when(metrics).record(any());
        assertThat(analyze().analyze(TARGET, 20, 0, Verbosity.COMPACT).analysisId()).isNotBlank();
    }

    @Test
    void getEvidenceRecordsOneFollowupPerCallForAKnownAnalysisOnly() {
        AnalysisResult known = new AnalysisResult("A-1", "r", "rev", "analyze_impact", 0, 0, List.of(), List.of(),
                Instant.now().plusSeconds(60), List.of(new Evidence("e1", EvidenceCategory.CALLER, "repo://r/a#A", "a", 1, 2,
                        "rev", "dylext_ast", Freshness.VERIFIED, "sig", 1, true)));
        when(store.find(org.mockito.ArgumentMatchers.eq("A-1"), any(Instant.class))).thenReturn(Optional.of(known));
        when(store.findEvidence(org.mockito.ArgumentMatchers.eq("A-1"), any(), any())).thenReturn(known.evidence());
        GetEvidenceService svc = new GetEvidenceService(store, () -> null, null, null, () -> metrics);

        svc.getEvidence("A-1", List.of("e1", "e1"), 0);
        verify(metrics).followup("A-1");

        try {
            svc.getEvidence("nope", List.of("e1"), 0);
        } catch (RuntimeException expected) {
            // ANALYSIS_EXPIRED
        }
        verify(metrics, never()).followup("nope");
    }

    @Test
    void aFailingFollowupNeverFailsGetEvidence() {
        AnalysisResult known = new AnalysisResult("A-2", "r", "rev", "analyze_impact", 0, 0, List.of(), List.of(),
                Instant.now().plusSeconds(60), List.of());
        when(store.find(org.mockito.ArgumentMatchers.eq("A-2"), any(Instant.class))).thenReturn(Optional.of(known));
        when(store.findEvidence(org.mockito.ArgumentMatchers.eq("A-2"), any(), any())).thenReturn(List.of());
        doThrow(new IllegalStateException("db")).when(metrics).followup("A-2");
        GetEvidenceService svc = new GetEvidenceService(store, () -> null, null, null, () -> metrics);
        assertThat(svc.getEvidence("A-2", List.of(), 0).analysisId()).isEqualTo("A-2");
    }
}
