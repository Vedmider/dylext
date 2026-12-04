package io.github.vedmider.dylext.adapter.in.mcp;

import io.github.vedmider.dylext.SharedPostgresTestBase;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S2.7-symbol-uri-first-class.md (completion: versioned output contract). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ContractVersionFromSpecIT extends SharedPostgresTestBase {


    private static final String REPO = "cv1";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired
    private McpDispatcher dispatcher;
    @Autowired
    private IndexUseCase index;
    @TempDir
    Path dir;
    private String hotId;

    @BeforeEach
    void setup() throws Exception {
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/T.java"), "package p;\npublic class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("p/A.java"), "package p;\npublic class A { void a() { new T().hot(); } }\n");
        Files.createDirectories(dir.resolve("p/odd dir#1"));
        Files.writeString(dir.resolve("p/odd dir#1/U 100%.java"),
                "package p;\npublic class U { void u() { new T().hot(); } }\n");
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
    void version1OnRequestKeepsLegacyIdsAndNoArgumentIsVersion2() throws Exception {
        JsonNode plain = call("impact_of", "{\"symbolId\":\"" + hotId + "\"}").path("result");
        JsonNode v1 = call("impact_of", "{\"symbolId\":\"" + hotId + "\",\"contractVersion\":1}").path("result");

        assertThat(v1.path("contractVersion").asInt()).isEqualTo(1);
        assertThat(idValues(v1.path("content").get(0).path("json"))).allMatch(i -> i.startsWith("cv1:"));
        assertThat(plain.path("contractVersion").asInt()).isEqualTo(2);
        assertThat(idValues(plain.path("content").get(0).path("json"))).allMatch(i -> i.startsWith("repo://cv1/"));
    }

    @Test
    void everyPayloadCarriesItsVersion() throws Exception {
        for (String[] t : new String[][] {{"list_repos", "{}"}, {"languages", "{}"},
                {"repo_overview", "{\"repo\":\"cv1\"}"}, {"search_symbols", "{\"repo\":\"cv1\",\"query\":\"hot\"}"},
                {"analyze_impact", "{\"repo\":\"cv1\",\"symbol\":\"hot\"}"},
                {"explain_symbol", "{\"repo\":\"cv1\",\"symbol\":\"hot\",\"contractVersion\":1}"}}) {
            JsonNode r = call(t[0], t[1]);
            assertThat(r.has("error")).as(t[0] + " " + r).isFalse();
            assertThat(r.path("result").path("contractVersion").asInt()).as(t[0])
                    .isEqualTo(t[1].contains("\"contractVersion\":1") ? 1 : 2);
        }
    }

    @Test
    void aPathWithReservedCharactersRoundTripsAsAUri() throws Exception {
        String id = REPO + ":p/odd dir#1/U 100%.java:p.U#u()";
        JsonNode r = call("get_digest", "{\"symbolId\":\"" + id + "\",\"contractVersion\":2}").path("result");
        List<String> ids = idValues(r.path("content").get(0).path("json"));
        assertThat(ids).contains("repo://cv1/p/odd%20dir%231/U%20100%25.java#p.U#u()");
        JsonNode back = call("get_digest", "{\"symbolId\":\"repo://cv1/p/odd%20dir%231/U%20100%25.java#p.U#u()\",\"contractVersion\":1}");
        assertThat(back.path("result").path("content").get(0).path("json").path("symbol").path("id").asText())
                .isEqualTo(id);
    }

    @Test
    void anUnknownVersionIsRejected() throws Exception {
        JsonNode r = call("impact_of", "{\"symbolId\":\"" + hotId + "\",\"contractVersion\":3}");
        assertThat(r.path("error").path("code").asInt()).isEqualTo(-32602);
    }
}
