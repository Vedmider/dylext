package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.29-identity-and-api-details.md (UC-G29.8), not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ContractVersionTwoByDefaultFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private McpDispatcher dispatcher;
    @Autowired
    private IndexUseCase index;

    private JsonNode search(String extraArgs) throws Exception {
        return new ObjectMapper().readTree(dispatcher.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":"
                + "\"tools/call\",\"params\":{\"name\":\"search_symbols\",\"arguments\":{\"repo\":\"cvd\","
                + "\"query\":\"hot\"" + extraArgs + "}}}")).path("result");
    }

    @Test
    void withoutConfigurationResultsAreVersion2WithCanonicalUris(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        index.index("cvd", dir.toString());

        JsonNode r = search("");

        assertThat(r.path("contractVersion").asInt()).isEqualTo(2);
        assertThat(r.path("content").get(0).path("json").get(0).path("id").asText()).startsWith("repo://cvd/");
    }

    @Test
    void version1StaysAvailableOnRequest(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        index.index("cvd", dir.toString());

        JsonNode r = search(",\"contractVersion\":1");

        assertThat(r.path("contractVersion").asInt()).isEqualTo(1);
        assertThat(r.path("content").get(0).path("json").get(0).path("id").asText()).startsWith("cvd:");
    }

    @Test
    void urisFromVersion2OutputAreAcceptedInIdArraysAndSignals(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { new T().hot(); } }\n");
        index.index("cvd", dir.toString());
        String hot = "repo://cvd/T.java#T#hot()";
        String caller = "repo://cvd/A.java#A#a()";

        JsonNode verified = call("verify_symbols", "{\"ids\":[\"" + hot + "\"]}");
        call("ingest_signals", "{\"repo\":\"cvd\",\"signals\":[{\"symbolId\":\"" + caller
                + "\",\"coverage\":0.0,\"callFrequency\":100}]}");
        JsonNode impact = call("impact_of", "{\"symbolId\":\"" + hot + "\"}");

        assertThat(verified.toString()).as(verified.toString()).contains("\"exists\":true");
        assertThat(impact.path("content").get(0).path("json").path("signalRanking").toString())
                .as(impact.toString()).contains("A#a()");
    }

    private JsonNode call(String tool, String args) throws Exception {
        return new ObjectMapper().readTree(dispatcher.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "}}")).path("result");
    }
}
