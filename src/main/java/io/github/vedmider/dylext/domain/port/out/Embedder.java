package io.github.vedmider.dylext.domain.port.out;

import java.util.List;

/** Turns texts into vectors (Sestacon {@code POST /api/embed}, specs/S5.11b); stores nothing. */
public interface Embedder {

    record Batch(String model, int dims, List<float[]> vectors) {
    }

    /** One vector per text, same order; throws when the embedder is unreachable or rejects the batch. */
    Batch embed(List<String> texts);

    /** The model the embedder currently reports (probes once if nothing was embedded yet). */
    String model();

    boolean healthy();
}
