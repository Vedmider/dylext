package io.github.vedmider.dylext.domain.port.out;

import java.util.List;
import java.util.Optional;

/**
 * In-process git access for dynamic context. A root may be the repo root or any folder inside the
 * work tree (e.g. one module of a multi-module repo): all paths are then relative to that root and
 * results are scoped to it. A non-git root reports {@link #isRepo} false.
 */
public interface VcsClient {

    /** True if {@code root} is, or lies inside, a git work tree. */
    boolean isRepo(String root);

    /** Current committed HEAD sha, or null if not a repo / no commits. */
    String headSha(String root);

    /** Checked-out branch name, {@code "(detached <sha>)"} when detached, null if not a repo. */
    String currentBranch(String root);

    /** Paths (relative to {@code root}) changed between {@code oldSha} and HEAD (added/modified/deleted). */
    List<String> changedFilesSince(String root, String oldSha);

    /** True if {@code sha} resolves to a commit in the repo (false after a history rewrite dropped it). */
    default boolean hasCommit(String root, String sha) {
        return true;
    }

    /** Recent commits touching {@code pathFilter} (null/blank = all of {@code root}), newest first. */
    List<Commit> recentCommits(String root, String pathFilter, int limit);

    /** Uncommitted changes vs HEAD (staged + unstaged + untracked, never ignored files) under {@code root}. */
    List<WorkingChange> workingChanges(String root, String pathFilter);

    /**
     * Files under {@code root} that git would consider: tracked or untracked, but not gitignored and not
     * inside a nested repository. Paths are relative to {@code root}. Empty when not a git work tree.
     */
    Optional<List<String>> listWorkingFiles(String root);

    /**
     * File-level diff with hunks between two revisions. {@code base} null = empty tree; {@code head} null = the working
     * tree (never ignored files). Renames are detected. Paths are relative to {@code root}.
     */
    List<FileDiff> diff(String root, String base, String head);

    /** Text of {@code path} at {@code revision} (null = working tree), or null when absent. */
    String readFile(String root, String revision, String path);

    /** Full sha of a revision expression ({@code HEAD}, a sha, {@code X^}), or null when it does not resolve. */
    String resolve(String root, String revision);

    /** Files (relative to {@code root}) in the tree of {@code revision}; null = {@link #listWorkingFiles}. */
    List<String> listFiles(String root, String revision);

    /** Best common ancestor of two commits, or null when they share none. */
    String mergeBase(String root, String a, String b);

    /** First-parent sha of a commit, or null for a root commit. */
    String firstParent(String root, String commit);

    record Commit(String sha, String author, String when, String message, List<String> files) {
    }

    /** One hunk; 1-based starts, a count of 0 marks a pure insertion (old) or deletion (new). */
    record Hunk(int oldStart, int oldCount, int newStart, int newCount) {
    }

    record FileDiff(String changeType, String oldPath, String newPath, boolean binary, List<Hunk> hunks) {
        public FileDiff {
            hunks = hunks == null ? List.of() : List.copyOf(hunks);
        }
    }

    record WorkingChange(String path, String changeType, String diff) {
    }
}
