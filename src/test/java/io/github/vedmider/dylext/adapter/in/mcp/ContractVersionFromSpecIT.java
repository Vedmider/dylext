package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.7-symbol-uri-first-class.md (completion: versioned output contract). */
@Testcontainers
@SpringBootTest(properties = "dylext.snapshots.async=false")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContractVersionFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    private static final String REPO = "cv1";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired
    private McpDispatcher dispatcher;
    @Autowired
    private IndexUseCase index;
    @TempDir
    static Path dir;
    private String hotId;

    @BeforeAll
    void setup() throws Exception {
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/T.java"), "package p;\npublic class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("p/A.java"), "package p;\npublic class A { void a() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        index.index(REPO, dir.toString());
        hotId = REPO + ":p/T.java:p.T#hot()";
    }

    private JsonNode call(String tool, String args) throws Exception {
        return json.readTree(dispatcher.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "}}"));
    }

    private static List<String> idValues(JsonNode n) {
        List<String> out = new ArrayList<>();
        collect(n, null, out);
        return out;
    }

    private static void collect(JsonNode n, String key, List<String> out) {
        if (n.isObject()) {
            n.fields().forEachRemaining(e -> collect(e.getValue(), e.getKey(), out));
        } else if (n.isArray()) {
            n.forEach(x -> collect(x, key, out));
        } else if (n.isTextual() && key != null && List.of("id", "symbolId", "srcId", "dstId", "callers", "tests")
                .contains(key)) {
            out.add(n.asText());
        }
    }

    @Test
    void version2EmitsOnlyStoredUrisThatRoundTripAsInputs() throws Exception {
        for (String[] t : new String[][] {{"search_symbols", "{\"repo\":\"cv1\",\"query\":\"hot\",\"contractVersion\":2}"},
                {"outline", "{\"repo\":\"cv1\",\"path\":\"p/T.java\",\"contractVersion\":2}"},
                {"get_digest", "{\"symbolId\":\"" + hotId + "\",\"contractVersion\":2}"},
                {"impact_of", "{\"symbolId\":\"" + hotId + "\",\"contractVersion\":2}"}}) {
            JsonNode r = call(t[0], t[1]).path("result");
            List<String> ids = idValues(r.path("content").get(0).path("json"));
            assertThat(ids).as(t[0]).isNotEmpty().allMatch(i -> i.startsWith("repo://cv1/"));
            assertThat(r.path("contractVersion").asInt()).as(t[0]).isEqualTo(2);
            JsonNode back = call("get_digest", "{\"symbolId\":" + json.writeValueAsString(ids.get(0)) + "}");
            assertThat(back.has("error")).as(t[0] + " round trip " + ids.get(0)).isFalse();
        }
    }

    @Test
    void version1OrNoArgumentIsUnchangedAndCarriesNoVersionField() throws Exception {
        JsonNode plain = call("impact_of", "{\"symbolId\":\"" + hotId + "\"}").path("result");
        JsonNode v1 = call("impact_of", "{\"symbolId\":\"" + hotId + "\",\"contractVersion\":1}").path("result");

        assertThat(v1.path("content")).isEqualTo(plain.path("content"));
        assertThat(v1.has("contractVersion")).isFalse();
        assertThat(idValues(plain.path("content").get(0).path("json"))).allMatch(i -> i.startsWith("cv1:"));
    }

    @Test
    void anUnknownVersionIsRejected() throws Exception {
        JsonNode r = call("impact_of", "{\"symbolId\":\"" + hotId + "\",\"contractVersion\":3}");
        assertThat(r.path("error").path("code").asInt()).isEqualTo(-32602);
    }
}
