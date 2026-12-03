package io.github.vedmider.dylext.adapter.in.mcp;

import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.req;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.vedmider.dylext.application.ResponseCache;
import io.github.vedmider.dylext.domain.model.Session;
import io.github.vedmider.dylext.domain.model.SessionEntry;
import io.github.vedmider.dylext.domain.port.in.AnalysisMetricsUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.SessionUseCase;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Session memory and token accounting: session_*, ledger, savings. */
@Component
class SessionToolHandler implements ToolHandler {

    private static final Set<String> TOOLS = Set.of("session_start", "session_fact", "session_commit",
            "session_recall", "session_list", "session_close", "session_purge", "ledger", "savings");
    private static final int RECALL_FACTS_DEFAULT = 20;

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final SessionUseCase session;
    private final LedgerUseCase ledger;
    private final ResponseCache cache;
    private final AnalysisMetricsUseCase analysisMetrics;

    SessionToolHandler(SessionUseCase session, LedgerUseCase ledger, ResponseCache cache,
                       AnalysisMetricsUseCase analysisMetrics) {
        this.session = session;
        this.ledger = ledger;
        this.cache = cache;
        this.analysisMetrics = analysisMetrics;
    }

    @Override
    public Set<String> tools() {
        return TOOLS;
    }

    @Override
    public Object call(String name, JsonNode args) {
        return switch (name) {
            case "session_start" -> session.start(req(args, "task"));
            case "session_fact" -> {
                Optional<String> warning = session.recordFact(req(args, "id"), ToolArgs.parseFact(args));
                Map<String, Object> ack = new LinkedHashMap<>();
                ack.put("ok", true);
                warning.ifPresent(w -> ack.put("warning", w));
                yield ack;
            }
            case "session_commit" -> session.commit(req(args, "id"), ToolArgs.parseEntries(args)).header();
            case "session_recall" -> recallView(session.recall(req(args, "id")).orElse(null), args);
            case "session_list" -> session.list(args.path("repo").asText(null),
                    ToolArgs.parseStatus(args.path("status").asText(null)),
                    args.path("text").asText(null), ToolArgs.clampTopK(args, 50));
            case "session_close" -> session.close(req(args, "id"));
            case "session_purge" -> Map.of("purged", session.purge());
            case "ledger" -> ledger.totals();
            case "savings" -> savingsSummary();
            default -> throw new IllegalArgumentException("unknown tool: " + name);
        };
    }

    /** Tiered read: default = all decisions + newest facts; full=true = everything; sections picks layers. */
    private Object recallView(Session s, JsonNode args) {
        if (s == null) {
            return null;
        }
        boolean full = args.path("full").asBoolean(false);
        Set<String> sections = new HashSet<>();
        JsonNode sectionsNode = args.get("sections");
        if (sectionsNode != null && sectionsNode.isArray()) {
            sectionsNode.forEach(x -> sections.add(x.asText("").toLowerCase()));
        }
        boolean wantDecisions = sections.isEmpty() || sections.contains("decisions");
        boolean wantFacts = sections.isEmpty() || sections.contains("facts");
        List<SessionEntry> decisions = wantDecisions ? s.decisions() : List.of();
        List<SessionEntry> facts;
        if (!wantFacts) {
            facts = List.of();
        } else if (full) {
            facts = s.facts();
        } else {
            int n = s.facts().size();
            facts = n <= RECALL_FACTS_DEFAULT ? s.facts() : s.facts().subList(n - RECALL_FACTS_DEFAULT, n);
        }
        return new Session(s.id(), s.task(), s.status(), s.repos(), decisions, facts, s.updatedAt());
    }

    /** Combined savings summary (I-015): ledger totals enriched with saved + savedPercent + per-tool breakdown. */
    private ObjectNode savingsSummary() {
        var t = ledger.totals();
        ObjectNode o = json.createObjectNode();
        o.put("calls", t.calls());
        o.put("tokensServed", t.tokensServed());
        o.put("baselineTokens", t.baselineTokens());
        o.put("saved", t.saved());
        o.put("savedPercent", Math.round(t.savedPercent() * 10.0) / 10.0);
        o.set("byTool", json.valueToTree(t.byTool()));
        o.set("cache", json.valueToTree(cache.stats()));
        o.set("analysis", json.valueToTree(analysisMetrics.summary()));
        return o;
    }
}
