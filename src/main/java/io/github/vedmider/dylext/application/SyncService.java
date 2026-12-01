package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.IndexGeneration;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Incremental sync: first run (no cursor, or a cursor a history rewrite made unreachable) does a full
 * index; later runs re-index only the files git reports changed since the stored cursor, then advance
 * the cursor to HEAD.
 */
@Service
public class SyncService implements SyncUseCase {

    private final IndexUseCase index;
    private final DigestStore store;
    private final VcsClient vcs;
    private final LanguageRouter router;

    private SnapshotRecorder snapshots = new SnapshotRecorder(null);

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSnapshots(SnapshotRecorder snapshots) {
        this.snapshots = snapshots;
    }

    public SyncService(IndexUseCase index, DigestStore store, VcsClient vcs, LanguageRouter router) {
        this.index = index;
        this.store = store;
        this.vcs = vcs;
        this.router = router;
    }

    @Override
    public SyncResult sync(String repo, String root) {
        RootPaths.requireDirectory(root);
        String head = vcs.headSha(root);
        String branch = vcs.currentBranch(root);
        Optional<String> cursor = store.repoCursor(repo);

        if (!vcs.isRepo(root) || cursor.isEmpty() || !vcs.hasCommit(root, cursor.get())
                || store.indexGeneration(repo) < IndexGeneration.CURRENT) {
            int changed = index.index(repo, root).filesIndexed();
            if (head != null) {
                store.saveRepoCursor(repo, head);
            }
            store.saveIndexGeneration(repo, IndexGeneration.CURRENT);
            return new SyncResult(repo, null, head, changed, true, branch);
        }

        boolean moved = head != null && !head.equals(cursor.get());
        boolean clean = moved && new WorktreeFingerprint(vcs).of(root) == null;
        Optional<String> snapshot = clean ? snapshots.begin(repo, head, null) : Optional.empty();
        List<String> changed;
        try {
            changed = vcs.changedFilesSince(root, cursor.get()).stream().filter(router::supports).toList();
            for (String rel : changed) {
                if (Files.exists(Path.of(root).resolve(rel))) {
                    index.indexFile(repo, root, rel);
                } else {
                    store.deleteFile(repo, rel);
                }
            }
        } catch (RuntimeException e) {
            snapshots.failed(snapshot);
            throw e;
        }
        if (head != null) {
            store.saveRepoCursor(repo, head);
        }
        snapshots.ready(snapshot, changed, () -> head != null && head.equals(store.repoCursor(repo).orElse(null)));
        return new SyncResult(repo, cursor.get(), head, changed.size(), false, branch);
    }
}
