package io.github.vedmider.dylext.application;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import io.github.vedmider.dylext.domain.model.IndexGeneration;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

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

    private final SnapshotRecorder snapshots;
    private final boolean overlay;

    public SyncService(IndexUseCase index, DigestStore store, VcsClient vcs, LanguageRouter router) {
        this(index, store, vcs, router, new SnapshotRecorder(null), false);
    }

    @Autowired
    public SyncService(IndexUseCase index, DigestStore store, VcsClient vcs, LanguageRouter router,
                       SnapshotRecorder snapshots, @Value("${dylext.sync.worktree-overlay:false}") boolean overlay) {
        this.index = index;
        this.store = store;
        this.vcs = vcs;
        this.router = router;
        this.snapshots = snapshots;
        this.overlay = overlay;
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
                store.saveRepoBranch(repo, branch);
            }
            store.saveIndexGeneration(repo, IndexGeneration.CURRENT);
            return new SyncResult(repo, null, head, changed, true, branch);
        }

        boolean moved = head != null && !head.equals(cursor.get());
        if (!overlay) {
            boolean clean = moved && new WorktreeFingerprint(vcs).of(root) == null;
            Optional<String> snapshot = clean ? snapshots.begin(repo, head, null) : Optional.empty();
            List<String> changed;
            try {
                changed = applyCommitted(repo, root, cursor.get());
            } catch (RuntimeException e) {
                snapshots.failed(snapshot);
                throw e;
            }
            if (head != null) {
                store.saveRepoCursor(repo, head);
                store.saveRepoBranch(repo, branch);
            }
            snapshots.ready(snapshot, changed, () -> head != null && head.equals(store.repoCursor(repo).orElse(null)));
            return new SyncResult(repo, cursor.get(), head, changed.size(), false, branch);
        }

        String oldFp = store.worktreeFingerprint(repo).orElse(null);
        WorktreeFingerprint.State tree = new WorktreeFingerprint(vcs).state(root);
        String fp = tree.fingerprint();
        boolean stateChanged = moved || !Objects.equals(fp, oldFp);
        String parent = stateChanged ? snapshots.readySnapshotOf(repo, cursor.get(), oldFp).orElse(null) : null;
        Optional<String> snapshot = stateChanged && head != null ? snapshots.begin(repo, head, fp) : Optional.empty();
        Set<String> touched = new LinkedHashSet<>();
        List<String> dirtyNow;
        try {
            touched.addAll(committedChanges(root, cursor.get()));
            dirtyNow = tree.changes().stream().map(VcsClient.WorkingChange::path).filter(router::supports).toList();
            Set<String> reverted = new LinkedHashSet<>(store.dirtyPaths(repo));
            reverted.removeAll(dirtyNow);
            touched.addAll(dirtyNow);
            touched.addAll(reverted);
            applyFromDisk(repo, root, touched);
        } catch (RuntimeException e) {
            snapshots.failed(snapshot);
            throw e;
        }
        if (head != null) {
            store.saveRepoCursor(repo, head);
            store.saveRepoBranch(repo, branch);
        }
        store.saveWorktreeState(repo, fp, dirtyNow);
        snapshots.ready(snapshot, List.copyOf(touched), parent, () -> head != null
                && head.equals(store.repoCursor(repo).orElse(null))
                && Objects.equals(fp, store.worktreeFingerprint(repo).orElse(null)));
        return new SyncResult(repo, cursor.get(), head, touched.size(), false, branch);
    }

    private List<String> committedChanges(String root, String cursor) {
        return vcs.changedFilesSince(root, cursor).stream().filter(router::supports).toList();
    }

    private List<String> applyCommitted(String repo, String root, String cursor) {
        List<String> changed = committedChanges(root, cursor);
        applyFromDisk(repo, root, changed);
        return changed;
    }

    private void applyFromDisk(String repo, String root, Collection<String> rels) {
        List<String> present = new ArrayList<>();
        for (String rel : rels) {
            if (Files.exists(Path.of(root).resolve(rel))) {
                present.add(rel);
            } else {
                store.deleteFile(repo, rel);
            }
        }
        if (!present.isEmpty()) {
            index.indexFiles(repo, root, present);
        }
    }

}
