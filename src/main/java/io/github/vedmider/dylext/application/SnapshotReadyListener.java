package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Snapshot;

/** Called after a snapshot became READY; failures are logged, never propagated to the publish. */
public interface SnapshotReadyListener {

    void onReady(Snapshot snapshot);
}
