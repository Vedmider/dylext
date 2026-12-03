package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.model.ChangeSet;

/** Builds the normalized ChangeSet of a commit or of the working tree (S4.1). */
public interface ChangeSetUseCase {

    /** {@code mode} commit | working_tree (null = working_tree); {@code commit} defaults to HEAD. */
    ChangeSet build(String repo, String mode, String commit);

    /** Cumulative PR change: merge-base(baseRef, headRef)..headRef; {@code headRef} defaults to HEAD (S4.5). */
    ChangeSet buildPullRequest(String repo, String baseRef, String headRef);

    /** Plain {@code base..head} between two commits (mode "range"), e.g. consecutive index events (S4.8). */
    ChangeSet buildRange(String repo, String base, String head);

    /** A ChangeSet built within its TTL, by id (S5.21); empty when unknown or expired. */
    default java.util.Optional<ChangeSet> find(String changesetId) {
        return java.util.Optional.empty();
    }
}
