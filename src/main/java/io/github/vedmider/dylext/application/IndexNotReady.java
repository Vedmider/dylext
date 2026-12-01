package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;

/** Guard shared by the workflows: a repo that is mid-index is not ready to be read (§16.C). */
final class IndexNotReady {

    private IndexNotReady() {}

    static void check(IndexActivity activity, String repo) {
        if (activity.isBuilding(repo)) {
            throw new DylextToolException(ErrorCode.INDEX_NOT_READY,
                    "repo is being indexed right now: " + repo + " (retry in a few seconds)");
        }
    }
}
