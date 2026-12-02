package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.model.IndexEvent;
import java.util.List;

/** Read side of the outbox for relays (S4.8). */
public interface IndexEventsUseCase {

    record Page(List<IndexEvent> events, long next) {
    }

    Page after(long seq, int limit);
}
