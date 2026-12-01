package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Authored from specs/S1.1c-index-not-ready.md, not from any implementation. */
class IndexNotReadyFromSpecTest {

    @TempDir
    Path tmp;

    @Test
    void buildingIsTrueOnlyBetweenBeginAndEndPerRepo() {
        IndexActivity a = new IndexActivity();
        assertThat(a.isBuilding("r")).isFalse();
        a.begin("r");
        assertThat(a.isBuilding("r")).isTrue();
        assertThat(a.isBuilding("other")).isFalse();
        a.end("r");
        assertThat(a.isBuilding("r")).isFalse();
    }

    @Test
    void overlappingRunsNeedBothEnds() {
        IndexActivity a = new IndexActivity();
        a.begin("r");
        a.begin("r");
        a.end("r");
        assertThat(a.isBuilding("r")).isTrue();
        a.end("r");
        assertThat(a.isBuilding("r")).isFalse();
    }

    @Test
    void endWithoutBeginNeverGoesNegative() {
        IndexActivity a = new IndexActivity();
        a.end("r");
        a.begin("r");
        assertThat(a.isBuilding("r")).isTrue();
        a.end("r");
        assertThat(a.isBuilding("r")).isFalse();
    }

    private IndexService indexService(IndexActivity activity, DigestStore store) {
        IndexService s = new IndexService(mock(LanguageRouter.class), store, text -> text.length(),
                mock(VcsClient.class), new SimpleMeterRegistry());
        s.setActivity(activity);
        return s;
    }

    @Test
    void indexMarksTheRepoBuildingWhileItRunsAndClearsItAfter() {
        IndexActivity activity = new IndexActivity();
        DigestStore store = mock(DigestStore.class);
        AtomicBoolean sawBuilding = new AtomicBoolean();
        doAnswer(i -> {
            sawBuilding.set(activity.isBuilding("r"));
            return null;
        }).when(store).saveRepoRoot(anyString(), anyString());

        indexService(activity, store).index("r", tmp.toString());

        assertThat(sawBuilding).isTrue();
        assertThat(activity.isBuilding("r")).isFalse();
    }

    @Test
    void indexClearsTheFlagEvenWhenItThrows() {
        IndexActivity activity = new IndexActivity();
        DigestStore store = mock(DigestStore.class);
        doThrow(new IllegalStateException("db")).when(store).saveRepoRoot(anyString(), anyString());

        assertThatThrownBy(() -> indexService(activity, store).index("r", tmp.toString()))
                .isInstanceOf(IllegalStateException.class);

        assertThat(activity.isBuilding("r")).isFalse();
    }

    private static void notReady(Throwable t) {
        assertThat(t).isInstanceOf(DylextToolException.class);
        assertThat(((DylextToolException) t).errorCode()).isEqualTo(ErrorCode.INDEX_NOT_READY);
    }

    @Test
    void workflowsWithAnAbsentTargetRefuseWhileBuildingAndPrepareAnswersPartial() {
        RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
        ImpactUseCase impact = mock(ImpactUseCase.class);
        RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
        DigestStore digests = mock(DigestStore.class);
        AnalysisStore store = mock(AnalysisStore.class);
        AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();
        when(catalog.epochFor(anyString())).thenReturn(EpochRef.committed("r", "abc1234abc1234"));
        IndexActivity activity = new IndexActivity();

        PrepareImplementationContextService prepare = new PrepareImplementationContextService(retrieve, impact,
                catalog, store, t -> t.length(), orchestrator, Duration.ofSeconds(1), Duration.ofHours(1), 10, 1.0);
        AnalyzeImpactService analyze = new AnalyzeImpactService(retrieve, impact, catalog, store, t -> t.length(),
                orchestrator, Duration.ofSeconds(1), Duration.ofHours(1), 10, 1.0);
        ExplainSymbolService explain = new ExplainSymbolService(retrieve, impact, digests, catalog, store,
                t -> t.length(), orchestrator, Duration.ofSeconds(1), Duration.ofHours(1), 10, 1.0);
        prepare.setActivity(activity);
        analyze.setActivity(activity);
        explain.setActivity(activity);

        analyze.setPartialWaitMs(0);
        explain.setPartialWaitMs(0);
        when(retrieve.searchSymbols(any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(java.util.List.of());
        activity.begin("r");
        assertThat(prepare.prepare("r", "q", 5, 0, Verbosity.COMPACT).status())
                .isEqualTo(io.github.vedmider.dylext.domain.analysis.AnalysisStatus.PARTIAL);
        assertThatThrownBy(() -> analyze.analyze("r:a.java:A#m()", 5, 0, Verbosity.COMPACT))
                .satisfies(IndexNotReadyFromSpecTest::notReady);
        assertThatThrownBy(() -> explain.explain("r:a.java:A#m()", 5, 0, Verbosity.COMPACT))
                .satisfies(IndexNotReadyFromSpecTest::notReady);

        assertThat(prepare.prepare("other", "q", 5, 0, Verbosity.COMPACT).analysisId()).isNotBlank();
        activity.end("r");
        assertThat(prepare.prepare("r", "q", 5, 0, Verbosity.COMPACT).analysisId()).isNotBlank();
        orchestrator.close();
    }
}
