package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.model.ChangeSet;

import java.time.Duration;
import java.util.Optional;

/** Built ChangeSets kept for a TTL so a review can reuse one by id (specs/S5.21). */
public interface ChangeSetStore {

    void save(ChangeSet changeSet, Duration ttl);

    Optional<ChangeSet> find(String changesetId);
}
