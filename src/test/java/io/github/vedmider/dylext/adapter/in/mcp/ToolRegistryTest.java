package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.29-identity-and-api-details.md (UC-G29.6): the handler split keeps tools/list unchanged. */
class ToolRegistryTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void toolsListIsUnchanged() throws Exception {
        JsonNode got = json.readTree(McpDispatchers.withMocks().handle(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}")).path("result");
        if (Boolean.getBoolean("dylext.golden.update")) {   // an intended schema change: -Ddylext.golden.update=true
            Files.writeString(Path.of("src/test/resources/golden/tools-list.json"),
                    json.writerWithDefaultPrettyPrinter().writeValueAsString(got) + "\n");
        }
        try (InputStream in = getClass().getResourceAsStream("/golden/tools-list.json")) {
            JsonNode golden = json.readTree(in);
            assertThat(got.path("tools").size()).isEqualTo(golden.path("tools").size());
            for (int i = 0; i < golden.path("tools").size(); i++) {
                assertThat(got.path("tools").get(i)).as(golden.path("tools").get(i).path("name").asText())
                        .isEqualTo(golden.path("tools").get(i));
            }
        }
    }
}
