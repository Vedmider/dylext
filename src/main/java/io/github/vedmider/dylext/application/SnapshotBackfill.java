package io.github.vedmider.dylext.application;

import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** At startup repairs pre-V13 snapshots and adopts indexed repos (with a cursor) that have none (specs/S2.3/S2.4). */
@Component
public class SnapshotBackfill implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(SnapshotBackfill.class);

    private final DigestStore digests;
    private final SnapshotStore snapshots;
    private final boolean enabled;

    private final StoreRole role;

    public SnapshotBackfill(DigestStore digests, SnapshotStore snapshots, boolean enabled) {
        this(digests, snapshots, enabled, null);
    }

    @Autowired
    public SnapshotBackfill(DigestStore digests, SnapshotStore snapshots,
                            @Value("${dylext.snapshots.backfill:true}") boolean enabled, StoreRole role) {
        this.digests = digests;
        this.snapshots = snapshots;
        this.enabled = enabled;
        this.role = role;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (enabled) {
            run();
        }
    }

    /** Returns how many repos were adopted. */
    public int run() {
        if (role != null && role.reader()) {
            return 0;   // S4.10: only the owner writes the shared graph
        }
        int adopted = 0;
        for (DigestStore.RepoRow r : digests.listRepos()) {
            try {
                digests.resolvePendingEdges(r.repo());
                digests.classifyEdges(r.repo());
                snapshots.dropIncompleteReady(r.repo());
                if (r.cursor() != null && snapshots.backfill(r.repo(), r.cursor())) {
                    adopted++;
                }
            } catch (RuntimeException e) {
                LOG.warn("snapshot backfill failed for {}: {}", r.repo(), e.toString());
            }
        }
        return adopted;
    }
}
