package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;

/** Workflow guard while a repo is mid-index: wait for the target, else INDEX_NOT_READY (§16.C, specs/S2.11). */
final class IndexNotReady {

    private static final long POLL_MS = 50;

    private IndexNotReady() {}

    /**
     * Returns false when the repo is not building. While building: asks for the target's file first and waits up to
     * {@code waitMs} for {@code present} to hold; returns true (answer partial) or throws INDEX_NOT_READY.
     */
    static boolean awaitTarget(IndexActivity activity, String repo, String symbolId,
                               java.util.function.BooleanSupplier present, long waitMs) {
        if (!activity.isBuilding(repo)) {
            return false;
        }
        if (symbolId == null) {
            return true;
        }
        int a = symbolId.indexOf(':');
        int b = a < 0 ? -1 : symbolId.indexOf(':', a + 1);
        if (b > a) {
            activity.prioritize(repo, symbolId.substring(a + 1, b));
        }
        long deadline = System.nanoTime() + waitMs * 1_000_000;
        while (true) {
            if (present.getAsBoolean()) {
                return true;
            }
            if (System.nanoTime() >= deadline || !activity.isBuilding(repo)) {
                if (present.getAsBoolean()) {
                    return activity.isBuilding(repo);
                }
                throw new DylextToolException(ErrorCode.INDEX_NOT_READY, "repo is being indexed and " + symbolId
                        + " is not indexed yet: " + repo + " (retry in a few seconds)");
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DylextToolException(ErrorCode.INDEX_NOT_READY, "interrupted while waiting for " + repo);
            }
        }
    }

    /** The epoch to stamp on an answer: the indexed one, or the commit being built on a first-ever index. */
    static io.github.vedmider.dylext.domain.model.EpochRef epochOf(IndexActivity activity,
            io.github.vedmider.dylext.domain.model.EpochRef indexed, String repo, boolean building) {
        boolean unindexed = indexed == null
                || io.github.vedmider.dylext.domain.model.EpochRef.UNINDEXED.equals(indexed.commit());
        if (building && unindexed) {
            return io.github.vedmider.dylext.domain.model.EpochRef.committed(repo,
                    activity.buildingHead(repo).orElse("indexing"));
        }
        return indexed;
    }

    static void check(IndexActivity activity, String repo) {
        if (activity.isBuilding(repo)) {
            throw new DylextToolException(ErrorCode.INDEX_NOT_READY,
                    "repo is being indexed right now: " + repo + " (retry in a few seconds)");
        }
    }
}
