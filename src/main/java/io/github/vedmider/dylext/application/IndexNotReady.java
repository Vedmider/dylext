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
    /**
     * S5.27: mid-index, callers already stored still have pending edges (the walk resolves at its end); bind the
     * pending edges named like the target or its members now, so a partial answer lists the callers indexed so far.
     */
    static void bindTargetCallers(io.github.vedmider.dylext.domain.port.out.DigestStore store, String symbolId) {
        if (store == null || symbolId == null) {
            return;
        }
        String[] parts = symbolId.split(":", 3);
        if (parts.length != 3) {
            return;
        }
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (io.github.vedmider.dylext.domain.model.Symbol s : store.symbolsInFile(parts[0], parts[1])) {
            if (s.id().equals(symbolId) || s.id().startsWith(symbolId + "#")) {
                names.add(s.name());
            }
        }
        store.resolvePendingEdgesFor(parts[0], names);
    }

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
