package io.github.vedmider.dylext.domain.port.out;

import java.util.List;

/** Symbol vectors keyed by embed text and model (specs/S5.11b). */
public interface EmbeddingStore {

    record Pending(String embedKey, String text) {
    }

    record Progress(int embedded, int total) {
    }

    /** Sets {@code embed_key} for up to {@code limit} symbols that have none; returns how many. */
    int backfillKeys(int limit);

    /** Keys used by live symbols but not embedded for {@code model}: types, then public members, then the rest. */
    List<Pending> missing(String model, int limit);

    void save(String model, int dims, List<String> keys, List<float[]> vectors);

    Progress progress(String repo, String model);

    /** Drops rows of other models and rows no live symbol uses; returns rows deleted. */
    int collectGarbage(String model);
}
