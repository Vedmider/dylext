package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.adapter.in.mcp.McpDispatcher;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.7-symbol-uri-first-class.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SymbolUriFirstClassFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    private final ObjectMapper json = new ObjectMapper();

    @Autowired
    private IndexUseCase index;
    @Autowired
    private DigestStore digests;
    @Autowired
    private McpDispatcher dispatcher;
    @Autowired
    private JdbcTemplate jdbc;

    private JsonNode call(String tool, String args) throws Exception {
        return json.readTree(dispatcher.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "}}"));
    }

    private static JsonNode body(JsonNode r) {
        JsonNode c = r.path("result").path("content").get(0);
        return c.has("json") ? c.get("json") : c;
    }

    private Path fixture(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/T.java"), "package p;\npublic class T { public void hot(String s) {} }\n");
        Files.writeString(dir.resolve("p/A.java"), "package p;\npublic class A { void a() { new T().hot(\"x\"); } }\n");
        try (org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        return dir;
    }

    @Test
    void everySymbolStoresItsCanonicalUriUniquelyAndExternalMappingsCascade(@TempDir Path dir) throws Exception {
        String repo = "uri1";
        index.index(repo, fixture(dir).toString());

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, symbol_uri FROM symbols WHERE repo = ?", repo);
        assertThat(rows).isNotEmpty().allSatisfy(r ->
                assertThat(r.get("symbol_uri")).isEqualTo(SymbolUri.fromId((String) r.get("id"))));
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT symbol_uri) FROM symbols WHERE repo = ?", Integer.class,
                repo)).isEqualTo(rows.size());
        String id = (String) rows.get(0).get("id");
        assertThat(digests.idForUri(SymbolUri.fromId(id))).contains(id);
        assertThat(digests.uriForId(id)).contains(SymbolUri.fromId(id));

        String aUri = jdbc.queryForObject("SELECT symbol_uri FROM symbols WHERE repo = ? AND file_path = 'p/A.java' "
                + "LIMIT 1", String.class, repo);
        jdbc.update("INSERT INTO provider_mappings (provider, external_id, symbol_uri) VALUES ('scip', 'ext-1', ?)", aUri);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_mappings WHERE provider = 'dylext'",
                Integer.class)).isZero();
        digests.deleteFile(repo, "p/A.java");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_mappings WHERE external_id = 'ext-1'",
                Integer.class)).isZero();
    }

    @Test
    void theStoredUriCannotBeWrittenToDisagreeWithTheRow(@TempDir Path dir) throws Exception {
        String repo = "uri2";
        index.index(repo, fixture(dir).toString());
        String id = jdbc.queryForObject("SELECT id FROM symbols WHERE repo = ? LIMIT 1", String.class, repo);

        assertThatThrownBy(() -> jdbc.update("UPDATE symbols SET symbol_uri = 'repo://other/x#y' WHERE id = ?", id))
                .hasMessageContaining("symbol_uri");
    }

    @Test
    void engineAndWorkflowToolsAcceptAUriAndAnswerAsForTheLegacyId(@TempDir Path dir) throws Exception {
        String repo = "uri3";
        index.index(repo, fixture(dir).toString());
        String id = digests.symbolsInFile(repo, "p/T.java").stream().filter(s -> s.name().equals("hot")).findFirst()
                .orElseThrow().id();
        String uri = SymbolUri.fromId(id);

        for (String tool : List.of("get_digest", "expand", "impact_of")) {
            JsonNode byId = body(call(tool, "{\"symbolId\":" + json.writeValueAsString(id) + "}"));
            JsonNode byUri = body(call(tool, "{\"symbolId\":" + json.writeValueAsString(uri) + "}"));
            assertThat(byUri).as(tool).isEqualTo(byId);
        }
        for (String tool : List.of("analyze_impact", "explain_symbol")) {
            JsonNode byId = body(call(tool, "{\"symbolId\":" + json.writeValueAsString(id) + "}"));
            JsonNode byUri = body(call(tool, "{\"symbolId\":" + json.writeValueAsString(uri) + "}"));
            assertThat(byUri.path("payload")).as(tool).isEqualTo(byId.path("payload"));
        }
    }

    @Test
    void anUnknownOrTraversingUriIsInvalidScope() throws Exception {
        JsonNode unknown = call("get_digest", "{\"symbolId\":\"repo://nope/x/Y.java#Y\"}");
        JsonNode traversal = call("impact_of", "{\"symbolId\":\"repo://nope/../etc/passwd#x\"}");

        assertThat(unknown.path("error").path("code").asInt()).isEqualTo(-32001);
        assertThat(unknown.path("error").path("message").asText()).contains("unknown symbol_uri");
        assertThat(traversal.path("error").path("code").asInt()).isEqualTo(-32001);
    }
}
