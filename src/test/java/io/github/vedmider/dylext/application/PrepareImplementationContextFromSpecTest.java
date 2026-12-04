package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.PrepareContextPayload;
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

/** Authored from specs/S1.6-prepare-implementation-context.md, not from any implementation. */
class PrepareImplementationContextFromSpecTest {

    private final RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
    private final ImpactUseCase impact = mock(ImpactUseCase.class);
    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private final AnalysisStore store = mock(AnalysisStore.class);
    private final Tokenizer tokenizer = text -> text.length();
    private final AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();
    private PrepareImplementationContextService service;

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
        service = new PrepareImplementationContextService(retrieve, impact, catalog, store, tokenizer,
                orchestrator, Duration.ofSeconds(5), Duration.ofHours(1), 1000);
    }

    @AfterEach
    void close() {
        orchestrator.close();
    }

    private static SymbolDigest target(String id, String name) {
        return new SymbolDigest(id, "METHOD", name, name + "()", "", 1, 5);
    }

    private void digestOf(String id) {
        int a = id.indexOf(':');
        int b = id.indexOf(':', a + 1);
        Symbol s = new Symbol(id, id.substring(0, a), id.substring(a + 1, b), "java", SymbolKind.METHOD,
                "n", id.substring(b + 1), "n()", "", 3, 9, List.of(), "h");
        when(retrieve.getDigest(id)).thenReturn(
                new Digest(s, new Skeleton(id, "h", "skel of " + id, 2), Optional.empty()));
    }

    private PrepareContextPayload payload(AnalysisEnvelope e) {
        return (PrepareContextPayload) e.payload();
    }

    @Test
    void twoTargetsYieldSequentialEvidenceWithCallerAndTestCategories() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(
                List.of(target("r:a.java:A#t1()", "t1"), target("r:b.java:B#t2()", "t2")));
        when(impact.impactOf(eq("r:a.java:A#t1()"), anyInt())).thenReturn(
                new Impact("r:a.java:A#t1()", List.of("r:c.java:C#c1()"), List.of("r:t.java:T#x()")));
        when(impact.impactOf(eq("r:b.java:B#t2()"), anyInt())).thenReturn(
                new Impact("r:b.java:B#t2()", List.of("r:d.java:D#c2()"), List.of()));
        for (String id : List.of("r:c.java:C#c1()", "r:t.java:T#x()", "r:d.java:D#c2()")) {
            digestOf(id);
        }

        AnalysisEnvelope e = service.prepare("r", "q", 5, 0);

        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
        assertThat(e.repoRevision()).isEqualTo("abc123");
        List<Evidence> ev = payload(e).fullEvidence();
        assertThat(ev).extracting(Evidence::evidenceId).containsExactly("e1", "e2", "e3");
        assertThat(ev).extracting(Evidence::category).containsExactly(
                EvidenceCategory.CALLER, EvidenceCategory.TEST_REF, EvidenceCategory.CALLER);
        assertThat(ev.get(0).subjectUri()).isEqualTo("repo://r/c.java#C#c1()");
        assertThat(ev.get(0).content()).isEqualTo("skel of r:c.java:C#c1()");
        assertThat(ev.get(0).freshness()).isEqualTo(Freshness.VERIFIED);
        assertThat(ev.get(0).revision()).isEqualTo("abc123");
        assertThat(ev.get(0).includedInInitialResponse()).isTrue();
        assertThat(payload(e).targets()).hasSize(2);
        assertThat(e.omitted()).isEmpty();
    }

    @Test
    void persistedAnalysisHoldsExactlyTheReturnedEvidence() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(List.of(target("r:a.java:A#t1()", "t1")));
        when(impact.impactOf(eq("r:a.java:A#t1()"), anyInt())).thenReturn(
                new Impact("r:a.java:A#t1()", List.of("r:c.java:C#c1()"), List.of()));
        digestOf("r:c.java:C#c1()");

        AnalysisEnvelope e = service.prepare("r", "q", 5, 0);

        ArgumentCaptor<AnalysisResult> saved = ArgumentCaptor.forClass(AnalysisResult.class);
        verify(store).save(saved.capture());
        assertThat(saved.getValue().analysisId()).isEqualTo(e.analysisId());
        assertThat(saved.getValue().workflow()).isEqualTo("prepare_implementation_context");
        assertThat(saved.getValue().evidence()).isEqualTo(payload(e).fullEvidence());
    }

    @Test
    void sharedCallerAcrossTargetsIsOneEvidenceRow() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(
                List.of(target("r:a.java:A#t1()", "t1"), target("r:b.java:B#t2()", "t2")));
        when(impact.impactOf(anyString(), anyInt())).thenReturn(
                new Impact("x", List.of("r:c.java:C#shared()"), List.of()));
        digestOf("r:c.java:C#shared()");

        assertThat(payload(service.prepare("r", "q", 5, 0)).fullEvidence()).hasSize(1);
    }

    @Test
    void failingImpactLookupIsPartialWithIndexPartialAndOtherTargetsSurvive() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(
                List.of(target("r:a.java:A#t1()", "t1"), target("r:b.java:B#t2()", "t2")));
        when(impact.impactOf(eq("r:a.java:A#t1()"), anyInt())).thenThrow(new IllegalStateException("db"));
        when(impact.impactOf(eq("r:b.java:B#t2()"), anyInt())).thenReturn(
                new Impact("r:b.java:B#t2()", List.of("r:d.java:D#c2()"), List.of()));
        digestOf("r:d.java:D#c2()");

        AnalysisEnvelope e = service.prepare("r", "q", 5, 0);

        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.limitations()).containsExactly(Limitation.INDEX_PARTIAL);
        assertThat(payload(e).fullEvidence()).hasSize(1);
    }

    @Test
    void noMatchingSymbolsIsCompleteEmptyAndStillPersisted() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(List.of());

        AnalysisEnvelope e = service.prepare("r", "q", 5, 0);

        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
        assertThat(payload(e).targets()).isEmpty();
        assertThat(payload(e).fullEvidence()).isEmpty();
        verify(store).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void unindexedRepoIsInvalidScope() {
        when(catalog.epochFor("ghost")).thenReturn(EpochRef.committed("ghost", null));
        assertThatThrownBy(() -> service.prepare("ghost", "q", 5, 0))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode())
                        .isEqualTo(ErrorCode.INVALID_SCOPE));
    }

    @Test
    void blankRepoOrQueryIsRejected() {
        assertThatThrownBy(() -> service.prepare(" ", "q", 5, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.prepare("r", "", 5, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void topKIsClampedToOneThroughTwenty() {
        when(retrieve.findSymbols(eq("r"), eq("q"), anyInt())).thenReturn(List.of());
        service.prepare("r", "q", 500, 0);
        service.prepare("r", "q", 0, 0);
        verify(retrieve).findSymbols("r", "q", 20);
        verify(retrieve).findSymbols("r", "q", 5);
    }

    @Test
    void omittedEntriesListOnlyTheDroppedIdsOfTheirOwnCategory() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(List.of(target("r:a.java:A#t1()", "t1")));
        List<String> callers = new ArrayList<>();
        List<String> tests = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            callers.add("r:c" + i + ".java:C#m()");
            tests.add("r:t" + i + ".java:T#x()");
        }
        callers.forEach(this::digestOf);
        tests.forEach(this::digestOf);
        when(impact.impactOf(eq("r:a.java:A#t1()"), anyInt())).thenReturn(
                new Impact("r:a.java:A#t1()", callers, tests));
        int full = service.prepare("r", "q", 5, 0).tokensUsed();

        AnalysisEnvelope e = service.prepare("r", "q", 5, full * 3 / 4);

        List<Evidence> ev = payload(e).fullEvidence();
        assertThat(e.omitted()).isNotEmpty();
        assertThat(ev).as("budget must leave some rows shown").isNotEmpty();
        List<String> shownIds = ev.stream().map(Evidence::evidenceId).toList();
        for (var entry : e.omitted()) {
            long shownOfCategory = ev.stream().filter(x -> x.category().wire().equals(entry.category())).count();
            assertThat(entry.evidenceIds()).hasSize(entry.count()).doesNotContainAnyElementsOf(shownIds);
            assertThat(shownOfCategory + entry.count()).as(entry.category()).isEqualTo(4);
        }
    }

    @Test
    void theEnvelopeEchoesAPositiveBudgetAndReportsANegativeOneAsZero() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(List.of());

        assertThat(service.prepare("r", "q", 5, 500).tokenBudget()).isEqualTo(500);
        assertThat(service.prepare("r", "q", 5, -3).tokenBudget()).isZero();
    }

    @Test
    void callersBeyondTenPerTargetAreNotReturned() {
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(List.of(target("r:a.java:A#t1()", "t1")));
        List<String> callers = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            String id = "r:c" + i + ".java:C#m()";
            callers.add(id);
            digestOf(id);
        }
        when(impact.impactOf(eq("r:a.java:A#t1()"), anyInt())).thenReturn(
                new Impact("r:a.java:A#t1()", callers, List.of()));

        assertThat(payload(service.prepare("r", "q", 5, 0)).fullEvidence()).hasSize(10);
    }

    @Test
    void enumsSerializeAsTheirWireStrings() throws Exception {
        ObjectMapper json = new ObjectMapper();
        assertThat(json.writeValueAsString(Limitation.SESTACON_UNAVAILABLE)).isEqualTo("\"sestacon_unavailable\"");
        assertThat(json.writeValueAsString(AnalysisStatus.COMPLETE)).isEqualTo("\"complete\"");
        assertThat(json.writeValueAsString(EvidenceCategory.TEST_REF)).isEqualTo("\"test_ref\"");
        assertThat(json.writeValueAsString(Freshness.POTENTIALLY_STALE)).isEqualTo("\"potentially_stale\"");
    }

    @Test
    void noReadableCheckoutGivesRulesUnavailableNotAnError() {
        io.github.vedmider.dylext.domain.port.out.DigestStore digests =
                org.mockito.Mockito.mock(io.github.vedmider.dylext.domain.port.out.DigestStore.class);
        when(digests.repoRoot("r")).thenReturn(java.util.Optional.empty());
        ReviewRuleResolver rules = org.mockito.Mockito.mock(ReviewRuleResolver.class);
        service = new PrepareImplementationContextService(retrieve, impact, catalog, store, tokenizer, orchestrator,
                WorkflowContext.builder().digests(digests).build(), () -> rules, () -> null, Duration.ofSeconds(5),
                Duration.ofHours(1), 1000, 1.0);
        when(retrieve.findSymbols("r", "q", 5)).thenReturn(List.of(target("r:a.java:A#t1()", "t1")));

        AnalysisEnvelope e = service.prepare("r", "q", 5, 0);

        assertThat(e.limitations()).contains(io.github.vedmider.dylext.domain.analysis.Limitation.RULES_UNAVAILABLE);
    }

    @Test
    void aTypeRanksBeforeItsOwnConstructorsAmongTheTargets() {
        List<SymbolDigest> ctors = List.of(
                new SymbolDigest("r:G.java:G#G(int)", "CONSTRUCTOR", "G", "G(int)", "", 3, 3),
                new SymbolDigest("r:G.java:G#G(long)", "CONSTRUCTOR", "G", "G(long)", "", 4, 4),
                new SymbolDigest("r:G.java:G#G(String)", "CONSTRUCTOR", "G", "G(String)", "", 5, 5));
        List<SymbolDigest> wider = new java.util.ArrayList<>(ctors);
        wider.add(new SymbolDigest("r:G.java:G", "CLASS", "G", "class G", "", 1, 9));
        when(retrieve.findSymbols("r", "G", 3)).thenReturn(ctors);
        when(retrieve.findSymbols("r", "G", 9)).thenReturn(wider);

        AnalysisEnvelope e = service.prepare("r", "G", 3, 0);

        assertThat(((PrepareContextPayload) e.payload()).targets().get(0).id()).isEqualTo("r:G.java:G");
    }
}
