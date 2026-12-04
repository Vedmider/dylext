package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Authored from specs/S1.7-analyze-impact.md, not from any implementation. */
class AnalyzeImpactFromSpecTest {

    private static final String TARGET = "r:t.java:T#hit()";

    private final RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
    private final ImpactUseCase impact = mock(ImpactUseCase.class);
    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private final AnalysisStore store = mock(AnalysisStore.class);
    private final AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();
    private AnalyzeImpactService service;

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
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "abc123"));
        service = new AnalyzeImpactService(retrieve, impact, catalog, store, text -> text.length(),
                orchestrator, Duration.ofSeconds(5), Duration.ofHours(1), 1000);
        digestOf(TARGET);
    }

    @AfterEach
    void close() {
        orchestrator.close();
    }

    private void digestOf(String id) {
        int a = id.indexOf(':');
        int b = id.indexOf(':', a + 1);
        Symbol s = new Symbol(id, id.substring(0, a), id.substring(a + 1, b), "java", SymbolKind.METHOD,
                "n", id.substring(b + 1), "n()", "", 3, 9, List.of(), "h");
        when(retrieve.getDigest(id)).thenReturn(
                new Digest(s, new Skeleton(id, "h", "skel of " + id, 2), Optional.empty()));
    }

    private List<String> callers(int n) {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            String id = "r:c" + i + ".java:C#m()";
            digestOf(id);
            ids.add(id);
        }
        return ids;
    }

    private void impactIs(List<String> callers, List<String> tests, boolean ambiguous, String note) {
        when(impact.impactOf(TARGET, 0)).thenReturn(
                new Impact(TARGET, callers, tests, ambiguous, note));
    }

    private static AnalyzeImpactPayload payload(AnalysisEnvelope e) {
        return (AnalyzeImpactPayload) e.payload();
    }

    @Test
    void fullVerbosityCountsTheTargetUriAsContentForTheMetadataHeavyFlag() {
        impactIs(callers(1), List.of(), false, null);
        AnalysisEnvelope probe = service.analyze(TARGET, 20, 0, Verbosity.FULL);
        int content = "repo://r/t.java#T#hit()".length();
        for (Evidence e : payload(probe).fullEvidence()) {
            content += EvidenceView.contentTokens(e, Verbosity.FULL, text -> text.length());
        }
        double exactRatio = (probe.tokensUsed() - content) / (double) probe.tokensUsed();
        AnalyzeImpactService strict = new AnalyzeImpactService(retrieve, impact, catalog, store,
                text -> text.length(), orchestrator, WorkflowContext.none(), Duration.ofSeconds(5), Duration.ofHours(1), 1000,
                exactRatio + 1e-9);

        AnalysisEnvelope e = strict.analyze(TARGET, 20, 0, Verbosity.FULL);

        assertThat(e.limitations()).doesNotContain(Limitation.METADATA_HEAVY);
    }

    @Test
    void callersAndTestsWithinLimitAreCompleteAndConfirmed() {
        digestOf("r:t1.java:T1#x()");
        impactIs(callers(2), List.of("r:t1.java:T1#x()"), false, null);

        AnalysisEnvelope e = service.analyze(TARGET, 20, 0);

        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
        assertThat(e.repoRevision()).isEqualTo("abc123");
        assertThat(payload(e).target()).isEqualTo("repo://r/t.java#T#hit()");
        assertThat(payload(e).fullEvidence()).extracting(Evidence::evidenceId).containsExactly("e1", "e2", "e3");
        assertThat(payload(e).fullEvidence()).extracting(Evidence::category).containsExactly(
                EvidenceCategory.CALLER, EvidenceCategory.CALLER, EvidenceCategory.TEST_REF);
        assertThat(payload(e).effectiveCertainty()).isEqualTo(ImpactCertainty.CONFIRMED);
        assertThat(e.omitted()).isEmpty();
    }

    @Test
    void callersBeyondLimitAreOmittedButPersistedAndDrillable() {
        impactIs(callers(5), List.of(), false, null);

        AnalysisEnvelope e = service.analyze(TARGET, 2, 0);

        assertThat(payload(e).fullEvidence()).hasSize(2);
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.omitted()).singleElement().satisfies(o -> {
            assertThat(o.category()).isEqualTo("caller");
            assertThat(o.count()).isEqualTo(3);
            assertThat(o.evidenceIds()).containsExactly("e3", "e4", "e5");
        });
        ArgumentCaptor<AnalysisResult> saved = ArgumentCaptor.forClass(AnalysisResult.class);
        verify(store).save(saved.capture());
        assertThat(saved.getValue().evidence()).hasSize(5);
        assertThat(saved.getValue().evidence().stream().filter(Evidence::includedInInitialResponse)).hasSize(2);
        assertThat(saved.getValue().omitted()).isEqualTo(e.omitted());
        assertThat(saved.getValue().analysisId()).isEqualTo(e.analysisId());
    }

    @Test
    void rankedHotCallerSurvivesALimitThatWouldOtherwiseCutIt() {
        List<String> cs = callers(5);
        String hot = cs.get(4);
        when(impact.impactOf(TARGET, 0)).thenReturn(new Impact(TARGET, cs, List.of(), false, null,
                List.of(new ImpactUseCase.SignalRank(hot, 9.0))));

        AnalysisEnvelope e = service.analyze(TARGET, 1, 0);

        assertThat(payload(e).fullEvidence()).singleElement()
                .satisfies(ev -> assertThat(ev.subjectUri()).isEqualTo(
                        io.github.vedmider.dylext.domain.analysis.SymbolUri.fromId(hot)));
    }

    @Test
    void ambiguousOverloadIsPotentialImpactPartialWithLimitation() {
        impactIs(callers(1), List.of(), true, null);

        AnalysisEnvelope e = service.analyze(TARGET, 20, 0);

        assertThat(payload(e).effectiveCertainty()).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
        assertThat(payload(e).ambiguousOverload()).isTrue();
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.limitations()).contains(Limitation.UNRESOLVED_DYNAMIC_EDGES);
    }

    @Test
    void capabilityNoteIsSurfacedAndMakesTheResultPartial() {
        impactIs(List.of(), List.of(), false, "go is T1 (structure only)");

        AnalysisEnvelope e = service.analyze(TARGET, 20, 0);

        assertThat(payload(e).capabilityNote()).isEqualTo("go is T1 (structure only)");
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
    }

    @Test
    void callersBeyondTheListedIdsArePersistedAndGivenAsARange() {
        impactIs(callers(130), List.of(), false, null);

        AnalysisEnvelope e = service.analyze(TARGET, 20, 0);

        ArgumentCaptor<AnalysisResult> saved = ArgumentCaptor.forClass(AnalysisResult.class);
        verify(store).save(saved.capture());
        assertThat(saved.getValue().evidence()).hasSize(130);
        OmittedEntry callers = e.omitted().stream()
                .filter(o -> o.category().equals("caller")).findFirst().orElseThrow();
        assertThat(callers.count()).isEqualTo(110);
        assertThat(callers.evidenceIds()).hasSize(100);
        assertThat(callers.more()).isEqualTo("e121..e130");
        assertThat(e.omitted()).noneMatch(o -> o.category().endsWith("_unpersisted"));
    }

    @Test
    void failingCallerBatchIsPartialIndexPartialAndTestsStillReturn() {
        List<String> cs = callers(1);
        when(retrieve.getDigest(cs.get(0))).thenThrow(new IllegalStateException("db"));
        digestOf("r:t1.java:T1#x()");
        impactIs(cs, List.of("r:t1.java:T1#x()"), false, null);

        AnalysisEnvelope e = service.analyze(TARGET, 20, 0);

        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.limitations()).contains(Limitation.INDEX_PARTIAL);
        assertThat(payload(e).fullEvidence()).extracting(Evidence::category)
                .containsExactly(EvidenceCategory.TEST_REF);
    }

    @Test
    void unknownSymbolIsInvalidScopeNotAnEmptyImpact() {
        when(retrieve.getDigest(TARGET)).thenThrow(new NoSuchElementException("unknown symbol"));
        assertThatThrownBy(() -> service.analyze(TARGET, 20, 0))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode())
                        .isEqualTo(ErrorCode.INVALID_SCOPE));
    }

    @Test
    void unindexedRepoIsInvalidScope() {
        when(catalog.epochFor("ghost")).thenReturn(EpochRef.committed("ghost", null));
        assertThatThrownBy(() -> service.analyze("ghost:a.java:A#m()", 20, 0))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode())
                        .isEqualTo(ErrorCode.INVALID_SCOPE));
    }

    @Test
    void blankSymbolIdIsRejected() {
        assertThatThrownBy(() -> service.analyze(" ", 20, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void limitDefaultsToTwentyAndIsClampedToOneHundred() {
        impactIs(callers(130), List.of(), false, null);
        assertThat(payload(service.analyze(TARGET, 0, 0)).fullEvidence()).hasSize(20);
        assertThat(payload(service.analyze(TARGET, 500, 0)).fullEvidence()).hasSize(100);
    }

    @Test
    void certaintyAndNoStoreWriteForRejectedInputs() throws Exception {
        assertThat(new ObjectMapper().writeValueAsString(ImpactCertainty.POTENTIAL_IMPACT))
                .isEqualTo("\"potential_impact\"");
        when(retrieve.getDigest(TARGET)).thenThrow(new NoSuchElementException("unknown symbol"));
        assertThatThrownBy(() -> service.analyze(TARGET, 20, 0)).isInstanceOf(DylextToolException.class);
        org.mockito.Mockito.verify(store, org.mockito.Mockito.never()).save(any());
        org.mockito.Mockito.verify(impact, org.mockito.Mockito.never()).impactOf(any(), anyInt());
    }
}
