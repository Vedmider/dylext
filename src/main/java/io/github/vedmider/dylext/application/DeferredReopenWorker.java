package io.github.vedmider.dylext.application;

import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Drains hot-name / over-cap edge reopens off the interactive path (specs/S2.10). */
@Component
public class DeferredReopenWorker {

    private static final Logger LOG = LoggerFactory.getLogger(DeferredReopenWorker.class);

    private final DigestStore store;
    private final ResponseCache cache;
    private final int batch;

    private final StoreRole role;

    public DeferredReopenWorker(DigestStore store, ResponseCache cache, int batch) {
        this(store, cache, batch, null);
    }

    @Autowired
    public DeferredReopenWorker(DigestStore store, ResponseCache cache,
                                @Value("${dylext.edges.reopen-batch:5000}") int batch, StoreRole role) {
        this.store = store;
        this.cache = cache;
        this.batch = batch;
        this.role = role;
    }

    private volatile boolean failing;

    @Scheduled(fixedDelayString = "${dylext.edges.reopen-interval-ms:2000}")
    void scheduled() {
        try {
            drainOnce();
            if (failing) {
                failing = false;
                LOG.info("deferred edge reopen recovered");
            }
        } catch (RuntimeException e) {
            if (!failing) {
                failing = true;
                LOG.warn("deferred edge reopen failed (silenced until it recovers): {}", e.toString());
            } else {
                LOG.debug("deferred edge reopen still failing: {}", e.toString());
            }
        }
    }

    /** One batch per repo with pending edges; returns edges re-resolved. */
    public int drainOnce() {
        if (role != null && role.reader()) {
            return 0;   // S4.10: only the owner writes the shared graph
        }
        int done = 0;
        for (String repo : store.reposWithPendingReopen()) {
            done += store.drainPendingReopen(repo, batch);
        }
        if (done > 0) {
            cache.invalidateAll();
        }
        return done;
    }

    /** Drains a repo completely (synchronous snapshot capture). */
    public void drainAll(String repo) {
        while (store.hasPendingReopen(repo) && store.drainPendingReopen(repo, batch) > 0) {
            cache.invalidateAll();
        }
    }
}
