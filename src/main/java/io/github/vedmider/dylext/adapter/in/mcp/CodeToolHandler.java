package io.github.vedmider.dylext.adapter.in.mcp;

import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.clampLimit;
import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.clampTopK;
import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.req;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vedmider.dylext.application.StoreRole;
import io.github.vedmider.dylext.domain.port.in.AnnotateUseCase;
import io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase;
import io.github.vedmider.dylext.domain.port.in.DynamicContextUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexEventsUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase;
import io.github.vedmider.dylext.domain.port.in.SignalUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.in.VerifyUseCase;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Engine tools: catalog, symbol reads, blast radius, git state, index/sync, corpus, claims, signals. */
@Component
class CodeToolHandler implements ToolHandler {

    private static final Set<String> TOOLS = Set.of("outline", "list_repos", "repo_overview", "languages",
            "search_symbols", "get_digest", "set_summary", "expand", "impact_of", "recent_changes", "working_changes",
            "code_corpus", "verify_symbols", "index_events", "index", "sync", "verify_claims", "ingest_signals");

    private final RetrieveUseCase retrieve;
    private final RepoCatalogUseCase catalog;
    private final AnnotateUseCase annotate;
    private final ImpactUseCase impact;
    private final DynamicContextUseCase dynamic;
    private final IndexUseCase index;
    private final SyncUseCase sync;
    private final VerifyUseCase verify;
    private final SignalUseCase signals;
    private final IndexEventsUseCase indexEvents;
    private final CodeCorpusUseCase codeCorpus;
    private final SemanticSearchUseCase semantic;
    private final StoreRole storeRole;

    @Autowired
    CodeToolHandler(RetrieveUseCase retrieve, RepoCatalogUseCase catalog, AnnotateUseCase annotate,
                    ImpactUseCase impact, DynamicContextUseCase dynamic, IndexUseCase index, SyncUseCase sync,
                    VerifyUseCase verify, SignalUseCase signals, IndexEventsUseCase indexEvents,
                    ObjectProvider<CodeCorpusUseCase> codeCorpus, ObjectProvider<SemanticSearchUseCase> semantic,
                    ObjectProvider<StoreRole> storeRole) {
        this(retrieve, catalog, annotate, impact, dynamic, index, sync, verify, signals, indexEvents,
                codeCorpus.getIfAvailable(), semantic.getIfAvailable(), storeRole.getIfAvailable());
    }

    CodeToolHandler(RetrieveUseCase retrieve, RepoCatalogUseCase catalog, AnnotateUseCase annotate,
                    ImpactUseCase impact, DynamicContextUseCase dynamic, IndexUseCase index, SyncUseCase sync,
                    VerifyUseCase verify, SignalUseCase signals, IndexEventsUseCase indexEvents,
                    CodeCorpusUseCase codeCorpus, SemanticSearchUseCase semantic, StoreRole storeRole) {
        this.retrieve = retrieve;
        this.catalog = catalog;
        this.annotate = annotate;
        this.impact = impact;
        this.dynamic = dynamic;
        this.index = index;
        this.sync = sync;
        this.verify = verify;
        this.signals = signals;
        this.indexEvents = indexEvents;
        this.codeCorpus = codeCorpus;
        this.semantic = semantic;
        this.storeRole = storeRole;
    }

    @Override
    public Set<String> tools() {
        return TOOLS;
    }

    @Override
    public Object call(String name, JsonNode args) {
        return switch (name) {
            case "outline" -> {
                headOnly(name, args, req(args, "repo"));
                yield retrieve.outline(req(args, "repo"), req(args, "path"));
            }
            case "list_repos" -> catalog.listRepos();
            case "repo_overview" -> catalog.overview(req(args, "repo"));
            case "languages" -> catalog.languages();
            case "search_symbols" -> {
                headOnly(name, args, req(args, "repo"));
                yield searchSymbols(args);
            }
            case "get_digest" -> {
                String id = req(args, "symbolId");
                headOnly(name, args, id.startsWith("repo://") ? id.substring(7).split("/", 2)[0] : id.split(":", 2)[0]);
                yield retrieve.getDigest(id);
            }
            case "set_summary" -> annotate.annotate(req(args, "symbolId"), req(args, "text"));
            case "expand" -> retrieve.expand(req(args, "symbolId"));
            case "impact_of" -> impact.impactOf(req(args, "symbolId"), args.path("limit").asInt(0));
            case "recent_changes" -> dynamic.recentChanges(req(args, "repo"),
                    args.path("path").asText(null), clampLimit(args, 10));
            case "working_changes" -> dynamic.workingChanges(req(args, "repo"), args.path("path").asText(null));
            case "code_corpus" -> corpus().corpus(req(args, "repo"), args.path("offset").asInt(0),
                    args.path("limit").asInt(0));
            case "verify_symbols" -> corpus().verify(ToolArgs.stringList(args, "ids"));
            case "index_events" -> indexEvents.after(args.path("after").asLong(0), args.path("limit").asInt(0));
            case "index" -> {
                requireOwner("index");
                yield index.index(req(args, "repo"), req(args, "root"));
            }
            case "sync" -> {
                requireOwner("sync");
                yield sync.sync(req(args, "repo"), req(args, "root"));
            }
            case "verify_claims" -> verify.verify(req(args, "answer"), req(args, "repo"));
            case "ingest_signals" -> signals.ingest(req(args, "repo"), ToolArgs.parseSignals(args));
            default -> throw new IllegalArgumentException("unknown tool: " + name);
        };
    }

    private void headOnly(String tool, JsonNode args, String repo) {
        String revision = args.path("revision").asText(null);
        if (revision != null && !revision.isBlank()) {
            headOnly(tool, revision, catalog.epochFor(repo).commit());
        }
    }

    /** S5.35b UC-G35.2: these reads answer at the indexed HEAD only; another revision is rejected, never ignored. */
    static void headOnly(String tool, String revision, String head) {
        if (revision == null || revision.isBlank() || "HEAD".equalsIgnoreCase(revision)
                || revision.length() >= 7 && head != null && head.startsWith(revision)) {
            return;
        }
        throw new IllegalArgumentException(tool + " answers at the indexed HEAD only (" + (head == null ? "none"
                : head.substring(0, Math.min(12, head.length()))) + "); revision " + revision + " is not served - "
                + "omit revision or pass HEAD");
    }

    private Object searchSymbols(JsonNode args) {
        String prefix = args.path("pathPrefix").asText(null);
        String mode = args.path("mode").asText("lexical");
        if (!mode.isBlank() && !mode.equals("lexical")) {
            if (semantic == null) {
                throw new IllegalArgumentException("mode " + mode + " is not available on this server");
            }
            return semantic.search(req(args, "repo"), req(args, "query"), clampTopK(args, 10), prefix, mode);
        }
        return prefix == null || prefix.isBlank()
                ? retrieve.searchSymbols(req(args, "repo"), req(args, "query"), clampTopK(args, 10))
                : retrieve.searchSymbols(req(args, "repo"), req(args, "query"), clampTopK(args, 10), prefix);
    }

    private CodeCorpusUseCase corpus() {
        if (codeCorpus == null) {
            throw new IllegalArgumentException("code corpus is not available in this build");
        }
        return codeCorpus;
    }

    private void requireOwner(String tool) {
        if (storeRole != null && storeRole.reader()) {
            throw new IllegalArgumentException(tool + " is not available on a read-only replica "
                    + "(dylext.store.role=reader): the owner instance indexes this store");
        }
    }
}
