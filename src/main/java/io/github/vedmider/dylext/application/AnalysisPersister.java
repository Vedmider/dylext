package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Single persistence path for analyses: save, then TTL sweep and ring enforcement (§13.A). */
final class AnalysisPersister {

    private static final Logger LOG = LoggerFactory.getLogger(AnalysisPersister.class);

    private final AnalysisStore store;
    private final int ringSize;

    AnalysisPersister(AnalysisStore store, int ringSize) {
        this.store = store;
        this.ringSize = ringSize;
    }

    void persist(AnalysisResult result) {
        store.save(result);
        try {
            store.sweepExpired(Instant.now());
        } catch (RuntimeException e) {
            LOG.warn("analysis TTL sweep failed: {}", e.toString());
        }
        try {
            store.enforceRing(ringSize);
        } catch (RuntimeException e) {
            LOG.warn("analysis ring enforcement failed: {}", e.toString());
        }
    }
}
