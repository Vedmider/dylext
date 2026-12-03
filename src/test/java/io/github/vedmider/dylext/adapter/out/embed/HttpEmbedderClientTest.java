package io.github.vedmider.dylext.adapter.out.embed;

import com.sun.net.httpserver.HttpServer;
import io.github.vedmider.dylext.domain.port.out.Embedder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.11b-background-symbol-embeddings.md (UC-G11.14). */
class HttpEmbedderClientTest {

    private HttpServer stub;
    private String base;
    private final AtomicReference<String> roles = new AtomicReference<>();
    private final AtomicReference<String> key = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/embed", ex -> {
            roles.set(ex.getRequestHeaders().getFirst("X-Roles"));
            key.set(ex.getRequestHeaders().getFirst("X-Api-Key"));
            body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = "{\"model\":\"mini\",\"dimensions\":2,\"vectors\":[[0.5,-1.0],[0.25,0.0]]}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        stub.start();
        base = "http://127.0.0.1:" + stub.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        stub.stop(0);
    }

    @Test
    void sendsTheIndexerRoleAndParsesOneVectorPerText() {
        Embedder.Batch b = new HttpEmbedderClient(base, "").embed(List.of("a", "b"));

        assertThat(roles.get()).isEqualTo("indexer");
        assertThat(key.get()).isNull();
        assertThat(body.get()).contains("\"texts\":[\"a\",\"b\"]");
        assertThat(b.model()).isEqualTo("mini");
        assertThat(b.dims()).isEqualTo(2);
        assertThat(b.vectors()).hasSize(2);
        assertThat(b.vectors().get(0)).containsExactly(0.5f, -1.0f);
    }

    @Test
    void sendsTheConfiguredKeyInsteadOfRoles() {
        new HttpEmbedderClient(base, "k-123").embed(List.of("a", "b"));

        assertThat(key.get()).isEqualTo("k-123");
        assertThat(roles.get()).isNull();
    }
}
