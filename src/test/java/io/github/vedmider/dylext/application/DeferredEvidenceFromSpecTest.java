package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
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
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Authored from specs/S1.18-deferred-evidence.md. */
class DeferredEvidenceFromSpecTest {

    private static final String TARGET = "r:t.java:T#hit()";

    private final RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
    private final ImpactUseCase impact = mock(ImpactUseCase.class);
    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private final AnalysisStore store = mock(AnalysisStore.class);
    private final AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();

    @AfterEach
    void close() {
        orchestrator.close();
    }

    private static Digest digest(String id) {
        int a = id.indexOf(':');
        int b = id.indexOf(':', a + 1);
        Symbol s = new Symbol(id, "r", id.substring(a + 1, b), "java", SymbolKind.METHOD, "n", id.substring(b + 1),
                "n()", "", 3, 9, List.of(), "h");
        return new Digest(s, new Skeleton(id, "h", "skel of " + id, 7), Optional.empty());
    }

    private List<String> callers(int n) {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            ids.add("r:c" + i + ".java:C#m()");
        }
        return ids;
    }

    @Test
    void onlyTheShownRowsAreReadWithContentAndTheRestArePersistedDeferred() {
        List<String> callers = callers(300);
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "abc123"));
        when(retrieve.getDigest(anyString())).thenAnswer(i -> digest(i.getArgument(0)));
        when(retrieve.evidenceDigests(anyList())).thenAnswer(i -> RetrieveUseCase.eachDigest(retrieve,
                i.getArgument(0)));
        when(retrieve.evidenceStubs(anyList())).thenAnswer(i -> RetrieveUseCase.eachStub(retrieve, i.getArgument(0)));
        when(impact.workflowImpact(eq(TARGET), any(Integer.class), any())).thenReturn(new Impact(TARGET, callers,
                List.of()));
        AnalyzeImpactService service = new AnalyzeImpactService(retrieve, impact, catalog, store, String::length,
                orchestrator, Duration.ofSeconds(5), Duration.ofHours(1), 1000);

        service.analyze(TARGET, 20, 0, Verbosity.COMPACT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> read = ArgumentCaptor.forClass(List.class);
        verify(retrieve, atLeastOnce()).evidenceDigests(read.capture());
        assertThat(read.getAllValues().stream().flatMap(List::stream).filter(id -> !id.equals(TARGET)).count())
                .isLessThanOrEqualTo(20);
        ArgumentCaptor<AnalysisResult> saved = ArgumentCaptor.forClass(AnalysisResult.class);
        verify(store).save(saved.capture());
        List<Evidence> rows = saved.getValue().evidence();
        assertThat(rows).hasSizeGreaterThan(20);
        assertThat(rows.stream().filter(e -> !e.isDeferred())).hasSize(20);
        assertThat(rows.stream().filter(Evidence::isDeferred)).allMatch(e -> e.tokenCost() == 7 && e.startLine() == 3);
    }

    private Evidence deferred(String id, String symbolId) {
        return new Evidence(id, EvidenceCategory.CALLER, io.github.vedmider.dylext.domain.analysis.SymbolUri
                .fromId(symbolId), "c1.java", 3, 9, "abc123", "dylext_ast", Freshness.VERIFIED, "", 7, false);
    }

    private GetEvidenceService drillDown(List<Evidence> stored) {
        AnalysisResult result = new AnalysisResult("a1", "r", "abc123", "analyze_impact", 0, 0, List.of(), List.of(),
                Instant.now().plusSeconds(3600), stored);
        when(store.find(eq("a1"), any())).thenReturn(Optional.of(result));
        when(store.findEvidence(eq("a1"), anyList(), any())).thenReturn(stored);
        lenient().when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "abc123"));
        GetEvidenceService s = new GetEvidenceService(store);
        s.setCatalog(catalog);
        s.setRetrieve(retrieve, String::length);
        return s;
    }

    @Test
    void aDeferredRowIsMaterializedOnDrillDownAndWrittenBack() {
        String sid = "r:c1.java:C#m()";
        when(retrieve.evidenceDigests(List.of(sid))).thenReturn(Map.of(sid, digest(sid)));
        GetEvidenceService s = drillDown(List.of(deferred("e5", sid)));

        GetEvidencePayload p = (GetEvidencePayload) s.getEvidence("a1", List.of("e5"), 0).payload();

        assertThat(p.evidence()).singleElement().satisfies(e -> {
            assertThat(e.content()).isEqualTo("skel of " + sid);
            assertThat(e.isDeferred()).isFalse();
        });
        verify(store).materialize(eq("a1"), anyList());
    }

    @Test
    void aDeferredRowWhoseSymbolIsGoneIsReportedMissingNeverEmpty() {
        String sid = "r:gone.java:G#g()";
        when(retrieve.evidenceDigests(anyList())).thenThrow(new NoSuchElementException("unknown symbol: " + sid));
        when(retrieve.getDigest(sid)).thenThrow(new NoSuchElementException("unknown symbol: " + sid));
        GetEvidenceService s = drillDown(List.of(deferred("e9", sid)));

        GetEvidencePayload p = (GetEvidencePayload) s.getEvidence("a1", List.of("e9"), 0).payload();

        assertThat(p.evidence()).isEmpty();
        assertThat(p.missing()).containsExactly("e9");
    }
}
