package io.github.vedmider.dylext.application;

/** Published after a full index of {@code repo} at {@code root} (S5.30: the SQLite repo registry listens). */
public record RepoIndexedEvent(String repo, String root) {
}
