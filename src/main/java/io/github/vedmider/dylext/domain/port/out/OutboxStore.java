package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.model.IndexEvent;
import java.util.List;
import java.util.Optional;

/** Append-only event outbox (S4.8). */
public interface OutboxStore {

    /** Appends unless an event for the same snapshot exists; returns the stored event (with its seq). */
    IndexEvent append(IndexEvent event);

    Optional<IndexEvent> lastFor(String repo);

    List<IndexEvent> after(long seq, int limit);

    int prune(int keep);
}
