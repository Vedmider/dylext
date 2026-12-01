package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.7-symbol-uri-first-class.md: the server default version applies without the argument. */
@Testcontainers
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.contract.version=2"})
class ContractDefaultVersionFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private McpDispatcher dispatcher;
    @Autowired
    private IndexUseCase index;

    @Test
    void theServerDefaultVersion2AppliesWhenTheArgumentIsAbsent(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        index.index("cv2", dir.toString());

        JsonNode r = new ObjectMapper().readTree(dispatcher.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":"
                + "\"tools/call\",\"params\":{\"name\":\"search_symbols\",\"arguments\":{\"repo\":\"cv2\","
                + "\"query\":\"hot\"}}}")).path("result");

        assertThat(r.path("contractVersion").asInt()).isEqualTo(2);
        assertThat(r.path("content").get(0).path("json").get(0).path("id").asText()).startsWith("repo://cv2/");
    }
}
