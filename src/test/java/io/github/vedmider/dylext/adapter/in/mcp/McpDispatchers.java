package io.github.vedmider.dylext.adapter.in.mcp;

import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase;
import static org.mockito.Mockito.mock;

import io.github.vedmider.dylext.application.RequestResolver;
import io.github.vedmider.dylext.application.ResponseCache;
import io.github.vedmider.dylext.domain.port.in.AnalysisMetricsUseCase;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.AnnotateUseCase;
import io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase;
import io.github.vedmider.dylext.domain.port.in.DynamicContextUseCase;
import io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexEventsUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase;
import io.github.vedmider.dylext.domain.port.in.SessionUseCase;
import io.github.vedmider.dylext.domain.port.in.SignalUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.in.VerifyUseCase;
import java.util.List;

/** Builds a dispatcher with its tool handlers from use cases (test wiring). */
final class McpDispatchers {

    private McpDispatchers() {}

    static McpDispatcher of(IndexUseCase index, RetrieveUseCase retrieve, ImpactUseCase impact,
                            DynamicContextUseCase dynamic, LedgerUseCase ledger, SyncUseCase sync,
                            SessionUseCase session, VerifyUseCase verify, RepoCatalogUseCase catalog,
                            boolean epochEnabled, ResponseCache cache, SignalUseCase signals, AnnotateUseCase annotate,
                            GetEvidenceUseCase getEvidence, PrepareContextUseCase prepare, AnalyzeImpactUseCase analyze,
                            RequestResolver resolver, ExplainSymbolUseCase explain, AnalysisMetricsUseCase metrics,
                            ChangeSetUseCase changeSet, ReviewChangeUseCase review, IndexEventsUseCase events) {
        return of(index, retrieve, impact, dynamic, ledger, sync, session, verify, catalog, epochEnabled, cache,
                signals, annotate, getEvidence, prepare, analyze, resolver, explain, metrics, changeSet, review, events,
                null);
    }

    static McpDispatcher of(IndexUseCase index, RetrieveUseCase retrieve, ImpactUseCase impact,
                            DynamicContextUseCase dynamic, LedgerUseCase ledger, SyncUseCase sync,
                            SessionUseCase session, VerifyUseCase verify, RepoCatalogUseCase catalog,
                            boolean epochEnabled, ResponseCache cache, SignalUseCase signals, AnnotateUseCase annotate,
                            GetEvidenceUseCase getEvidence, PrepareContextUseCase prepare, AnalyzeImpactUseCase analyze,
                            RequestResolver resolver, ExplainSymbolUseCase explain, AnalysisMetricsUseCase metrics,
                            ChangeSetUseCase changeSet, ReviewChangeUseCase review, IndexEventsUseCase events,
                            SemanticSearchUseCase semantic) {
        List<ToolHandler> handlers = List.of(
                new CodeToolHandler(retrieve, catalog, annotate, impact, dynamic, index, sync, verify, signals, events,
                        null, semantic, null),
                new WorkflowToolHandler(prepare, analyze, explain, getEvidence, metrics, resolver),
                new ReviewToolHandler(changeSet, review, resolver),
                new SessionToolHandler(session, ledger, cache, metrics),
                new FileToolHandler(mock(FileToolsUseCase.class)));
        return new McpDispatcher(handlers, ledger, catalog, epochEnabled, cache, resolver,
                (io.github.vedmider.dylext.application.InteractiveActivity) null, 1);
    }

    static McpDispatcher withMocks() {
        return of(mock(IndexUseCase.class), mock(RetrieveUseCase.class), mock(ImpactUseCase.class),
                mock(DynamicContextUseCase.class), mock(LedgerUseCase.class), mock(SyncUseCase.class),
                mock(SessionUseCase.class), mock(VerifyUseCase.class), mock(RepoCatalogUseCase.class), true,
                new ResponseCache(false, 10), mock(SignalUseCase.class), mock(AnnotateUseCase.class),
                mock(GetEvidenceUseCase.class), mock(PrepareContextUseCase.class), mock(AnalyzeImpactUseCase.class),
                mock(RequestResolver.class), mock(ExplainSymbolUseCase.class), mock(AnalysisMetricsUseCase.class),
                mock(ChangeSetUseCase.class), mock(ReviewChangeUseCase.class), mock(IndexEventsUseCase.class));
    }
}
