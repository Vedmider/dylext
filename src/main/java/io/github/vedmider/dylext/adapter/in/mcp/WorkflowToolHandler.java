package io.github.vedmider.dylext.adapter.in.mcp;

import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.req;
import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.verbosity;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vedmider.dylext.application.RequestResolver;
import io.github.vedmider.dylext.domain.port.in.AnalysisMetricsUseCase;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Workflow tools: analyze_impact, explain_symbol, prepare_implementation_context, get_evidence, analysis_metrics. */
@Component
class WorkflowToolHandler implements ToolHandler {

    private static final Set<String> TOOLS = Set.of("prepare_implementation_context", "analyze_impact",
            "explain_symbol", "get_evidence", "analysis_metrics");

    private final PrepareContextUseCase prepareContext;
    private final AnalyzeImpactUseCase analyzeImpact;
    private final ExplainSymbolUseCase explainSymbol;
    private final GetEvidenceUseCase getEvidence;
    private final AnalysisMetricsUseCase analysisMetrics;
    private final RequestResolver resolver;

    WorkflowToolHandler(PrepareContextUseCase prepareContext, AnalyzeImpactUseCase analyzeImpact,
                        ExplainSymbolUseCase explainSymbol, GetEvidenceUseCase getEvidence,
                        AnalysisMetricsUseCase analysisMetrics, RequestResolver resolver) {
        this.prepareContext = prepareContext;
        this.analyzeImpact = analyzeImpact;
        this.explainSymbol = explainSymbol;
        this.getEvidence = getEvidence;
        this.analysisMetrics = analysisMetrics;
        this.resolver = resolver;
    }

    @Override
    public Set<String> tools() {
        return TOOLS;
    }

    @Override
    public Object call(String name, JsonNode args) {
        return switch (name) {
            case "prepare_implementation_context" -> {
                String repo = resolver.resolveRepo(args.path("repo").asText(null),
                        args.path("workspacePath").asText(null));
                resolver.checkRevision(repo, args.path("revision").asText(null));
                yield prepareContext.prepare(repo, req(args, "query"), args.path("topK").asInt(0),
                        args.path("tokenBudget").asInt(0), verbosity(args));
            }
            case "analyze_impact" -> analyzeImpact.analyze(targetSymbol(args), args.path("limit").asInt(0),
                    args.path("tokenBudget").asInt(0), verbosity(args), args.path("depth").asInt(1));
            case "explain_symbol" -> explainSymbol.explain(targetSymbol(args), args.path("limit").asInt(0),
                    args.path("tokenBudget").asInt(0), verbosity(args));
            case "get_evidence" -> getEvidence.getEvidence(req(args, "analysisId"), ToolArgs.parseEvidenceIds(args),
                    args.path("maxTokens").asInt(0));
            case "analysis_metrics" -> analysisMetrics.summary();
            default -> throw new IllegalArgumentException("unknown tool: " + name);
        };
    }

    /** symbolId as given, or repo|workspacePath + symbol name resolved server-side; revision must be HEAD. */
    private String targetSymbol(JsonNode args) {
        String bySymbolId = args.path("symbolId").asText(null);
        String repo = bySymbolId != null && !bySymbolId.isBlank() && bySymbolId.indexOf(':') > 0
                ? bySymbolId.substring(0, bySymbolId.indexOf(':'))
                : resolver.resolveRepo(args.path("repo").asText(null), args.path("workspacePath").asText(null));
        resolver.checkRevision(repo, args.path("revision").asText(null));
        return resolver.resolveSymbol(repo, bySymbolId, args.path("symbol").asText(null));
    }
}
