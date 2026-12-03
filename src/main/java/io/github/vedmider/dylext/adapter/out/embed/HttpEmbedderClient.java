package io.github.vedmider.dylext.adapter.out.embed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.vedmider.dylext.domain.port.out.Embedder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Sestacon {@code POST /api/embed} (directly, or through the gateway with an api key). */
@Component
@ConditionalOnProperty(name = "dylext.embedder.url")
public class HttpEmbedderClient implements Embedder {

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final String url;
    private final String apiKey;
    private volatile String model;

    public HttpEmbedderClient(@Value("${dylext.embedder.url}") String baseUrl,
                              @Value("${dylext.embedder.api-key:}") String apiKey) {
        this.url = baseUrl.replaceAll("/+$", "") + "/api/embed";
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    @Override
    public Batch embed(List<String> texts) {
        ObjectNode req = json.createObjectNode();
        req.putArray("texts").addAll(texts.stream().map(json.getNodeFactory()::textNode).toList());
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(req.toString()));
        if (apiKey.isBlank()) {
            b.header("X-Roles", "indexer");
        } else {
            b.header("X-Api-Key", apiKey);
        }
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                throw new IllegalStateException("embedder HTTP " + r.statusCode());
            }
            JsonNode body = json.readTree(r.body());
            List<float[]> vectors = new ArrayList<>();
            for (JsonNode v : body.path("vectors")) {
                float[] f = new float[v.size()];
                for (int i = 0; i < f.length; i++) {
                    f[i] = (float) v.get(i).asDouble();
                }
                vectors.add(f);
            }
            if (vectors.size() != texts.size()) {
                throw new IllegalStateException("embedder returned " + vectors.size() + " vectors for " + texts.size());
            }
            model = body.path("model").asText("default");
            return new Batch(model, body.path("dimensions").asInt(vectors.isEmpty() ? 0 : vectors.get(0).length),
                    vectors);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("embedder call interrupted", e);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("embedder unreachable: " + url, e);
        }
    }

    @Override
    public String model() {
        String m = model;
        return m != null ? m : embed(List.of("model probe")).model();
    }

    @Override
    public boolean healthy() {
        try {
            model();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
