package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Authored from specs/S5.29-identity-and-api-details.md (UC-G29.10), not from any implementation. */
class McpTraceFromSpecTest {

    private final ObjectMapper json = new ObjectMapper();
    private McpDispatcher dispatcher;

    @BeforeEach
    void setup() {
        dispatcher = McpDispatchers.withMocks();
    }

    @AfterEach
    void clear() {
        MDC.remove("traceId");
    }

    private JsonNode call(String args) throws Exception {
        return json.readTree(dispatcher.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"list_repos\",\"arguments\":" + args + "}}")).path("result");
    }

    @Test
    void traceIdInResultOnRequest() throws Exception {
        MDC.put("traceId", "trace-abc");
        assertThat(call("{\"includeTrace\":true}").path("traceId").asText()).isEqualTo("trace-abc");
    }

    @Test
    void withoutATraceContextANewIdIsReturned() throws Exception {
        String a = call("{\"includeTrace\":true}").path("traceId").asText();
        String b = call("{\"includeTrace\":true}").path("traceId").asText();
        assertThat(List.of(a, b)).allMatch(s -> s.length() >= 16);
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void noTraceIdUnlessAsked() throws Exception {
        MDC.put("traceId", "trace-abc");
        assertThat(call("{}").has("traceId")).isFalse();
    }
}
