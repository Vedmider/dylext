package io.github.vedmider.dylext.domain.port.out;

import java.util.List;

/** Symbol vectors keyed by embed text and model (specs/S5.11b). */
public interface EmbeddingStore {

    /** {@code preferred}: the symbol belongs to one of the repos asked for (embedded even under load, F-078). */
    record Pending(String embedKey, String text, boolean preferred) {
        public Pending(String embedKey, String text) {
            this(embedKey, text, false);
        }
    }

    record Progress(int embedded, int total) {
    }

    /** Sets {@code embed_key} for up to {@code limit} symbols that have none; returns how many. */
    int backfillKeys(int limit);

    /** Keys used by live symbols but not embedded for {@code model}: types, then public members, then the rest. */
    default List<Pending> missing(String model, int limit) {
        return missing(model, limit, List.of());
    }

    /** As {@link #missing(String, int)}, but symbols of {@code preferredRepos} come first. */
    List<Pending> missing(String model, int limit, List<String> preferredRepos);

    void save(String model, int dims, List<String> keys, List<float[]> vectors);

    Progress progress(String repo, String model);

    record Scored(String symbolId, double score) {
    }

    /** Live non-module symbols of the repo ranked by cosine similarity to {@code query} (current model only). */
    List<Scored> nearest(String repo, String model, float[] query, int limit, String pathPrefix);

    /** Builds the approximate-nearest-neighbour index of {@code model} if missing; true when one exists after. */
    default boolean ensureAnnIndex(String model) {
        return false;
    }

    /** Drops rows of other models and rows no live symbol uses; returns rows deleted. */
    int collectGarbage(String model);
}
