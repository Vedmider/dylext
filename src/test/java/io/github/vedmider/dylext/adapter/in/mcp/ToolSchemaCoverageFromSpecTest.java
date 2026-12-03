package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.vedmider.dylext.domain.port.in.DynamicContextUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.6-complete-tool-schemas.md (UC-G6.1-G6.4). */
class ToolSchemaCoverageFromSpecTest {

    private static final Map<String, String> TYPED = Map.ofEntries(
            Map.entry("limit", "integer"), Map.entry("topK", "integer"), Map.entry("tokenBudget", "integer"),
            Map.entry("offset", "integer"), Map.entry("maxTokens", "integer"), Map.entry("after", "integer"),
            Map.entry("contractVersion", "integer"), Map.entry("full", "boolean"), Map.entry("ids", "array"),
            Map.entry("evidenceIds", "array"), Map.entry("checkedRules", "array"), Map.entry("findings", "array"),
            Map.entry("signals", "array"), Map.entry("entries", "array"), Map.entry("sections", "array"));

    private final ObjectMapper json = new ObjectMapper();
    private McpDispatcher dispatcher;

    /** Records every key the dispatcher reads from the arguments object. */
    static final class TrackingNode extends ObjectNode {
        final Set<String> read = new LinkedHashSet<>();

        TrackingNode(ObjectNode src) {
            super(JsonNodeFactory.instance, new LinkedHashMap<>());
            src.fields().forEachRemaining(e -> set(e.getKey(), e.getValue()));
        }

        @Override
        public JsonNode get(String name) {
            read.add(name);
            return super.get(name);
        }

        @Override
        public JsonNode path(String name) {
            read.add(name);
            return super.path(name);
        }

        @Override
        public boolean has(String name) {
            read.add(name);
            return super.has(name);
        }

        @Override
        public boolean hasNonNull(String name) {
            read.add(name);
            return super.hasNonNull(name);
        }
    }

    @BeforeEach
    void setup() {
        io.github.vedmider.dylext.application.RequestResolver resolver =
                mock(io.github.vedmider.dylext.application.RequestResolver.class);
        when(resolver.resolveRepo(any(), any())).thenAnswer(i -> i.getArgument(0));
        dispatcher = McpDispatchers.of(mock(IndexUseCase.class), mock(RetrieveUseCase.class), mock(ImpactUseCase.class),
                mock(DynamicContextUseCase.class), mock(LedgerUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.SyncUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.SessionUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.VerifyUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase.class), true,
                new io.github.vedmider.dylext.application.ResponseCache(false, 10),
                mock(io.github.vedmider.dylext.domain.port.in.SignalUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.AnnotateUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase.class), resolver,
                mock(io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.AnalysisMetricsUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase.class),
                mock(io.github.vedmider.dylext.domain.port.in.IndexEventsUseCase.class));
    }

    private List<JsonNode> tools() throws Exception {
        JsonNode r = json.readTree(dispatcher.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"));
        List<JsonNode> out = new java.util.ArrayList<>();
        r.path("result").path("tools").forEach(out::add);
        return out;
    }

    private static ObjectNode argsFromSchema(JsonNode props) {
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        props.fields().forEachRemaining(e -> {
            JsonNode enums = e.getValue().path("enum");
            switch (e.getValue().path("type").asText()) {
                case "integer" -> args.put(e.getKey(), 1);
                case "boolean" -> args.put(e.getKey(), false);
                case "array" -> args.putArray(e.getKey());
                case "object" -> args.putObject(e.getKey());
                default -> args.put(e.getKey(), enums.isArray() && !enums.isEmpty() ? enums.get(0).asText() : "x");
            }
        });
        return args;
    }

    @Test
    void everyArgumentAToolReadsIsDeclared() throws Exception {
        Map<String, Set<String>> undeclared = new TreeMap<>();
        for (JsonNode t : tools()) {
            JsonNode props = t.path("inputSchema").path("properties");
            TrackingNode args = new TrackingNode(argsFromSchema(props));
            try {
                dispatcher.computePayload(t.path("name").asText(), args);
            } catch (RuntimeException expected) {
                // mocks answer null; only the keys read before that matter
            }
            Set<String> missing = new LinkedHashSet<>(args.read);
            props.fieldNames().forEachRemaining(missing::remove);
            if (!missing.isEmpty()) {
                undeclared.put(t.path("name").asText(), missing);
            }
        }
        assertThat(undeclared).as("arguments read but not declared in inputSchema.properties").isEmpty();
    }

    @Test
    void numericBooleanAndArrayArgumentsHaveTheirJsonTypes() throws Exception {
        Map<String, String> wrong = new TreeMap<>();
        for (JsonNode t : tools()) {
            t.path("inputSchema").path("properties").fields().forEachRemaining(e -> {
                String want = TYPED.get(e.getKey());
                if (want != null && !want.equals(e.getValue().path("type").asText())) {
                    wrong.put(t.path("name").asText() + "." + e.getKey(), e.getValue().path("type").asText());
                }
            });
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    void enumeratedArgumentsListTheirValues() throws Exception {
        for (JsonNode t : tools()) {
            JsonNode props = t.path("inputSchema").path("properties");
            if (props.has("verbosity")) {
                assertThat(props.path("verbosity").path("enum").toString()).as(t.path("name").asText())
                        .contains("compact").contains("full");
            }
            if (props.has("executionMode")) {
                assertThat(props.path("executionMode").path("enum").toString()).contains("fast").contains("extended");
            }
        }
        JsonNode changeSet = tools().stream().filter(t -> t.path("name").asText().equals("change_set")).findFirst()
                .orElseThrow();
        assertThat(changeSet.path("inputSchema").path("properties").path("mode").path("enum").toString())
                .contains("working_tree").contains("commit");
    }

    @Test
    void alternativeArgumentsAreOptionalAndStillValidated() throws Exception {
        JsonNode analyze = tools().stream().filter(t -> t.path("name").asText().equals("analyze_impact")).findFirst()
                .orElseThrow();
        JsonNode schema = analyze.path("inputSchema");
        assertThat(schema.path("properties").has("repo")).isTrue();
        assertThat(schema.path("properties").has("symbol")).isTrue();
        assertThat(schema.path("properties").has("symbolId")).isTrue();
        assertThat(schema.path("required").toString()).doesNotContain("symbol").doesNotContain("repo");
    }
}
