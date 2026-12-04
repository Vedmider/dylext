package io.github.vedmider.dylext.domain.port.out;

import java.util.Collection;
import java.util.Optional;

/** Which instance indexes which repo, shared through the store (specs/S5.37 UC-G37.2); times in epoch ms. */
public interface IndexActivityStore {

    void begin(String repo, String holder, String head, long now);

    void end(String repo, String holder);

    void heartbeat(String holder, Collection<String> repos, long now);

    /** Another holder's activity on {@code repo} with a heartbeat after {@code since}. */
    Optional<Active> activeElsewhere(String repo, String holder, long since);

    record Active(String holder, String head) {
    }
}
