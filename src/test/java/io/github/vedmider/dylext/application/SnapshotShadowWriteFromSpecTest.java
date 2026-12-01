package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

/** Authored from specs/S2.1-snapshot-entity-and-store.md (shadow-write rules), not from any implementation. */
class SnapshotShadowWriteFromSpecTest {

    @TempDir
    Path tmp;

    private final DigestStore digests = mock(DigestStore.class);
    private final VcsClient vcs = mock(VcsClient.class);
    private final SnapshotStore snapshots = mock(SnapshotStore.class);
    private IndexService index;

    private static Snapshot snap(String id, String base) {
        return new Snapshot(id, "r", base, null, null, Snapshot.Status.BUILDING, Instant.now(), Instant.now());
    }

    @BeforeEach
    void setup() {
        index = new IndexService(mock(LanguageRouter.class), digests, text -> text.length(), vcs,
                new SimpleMeterRegistry());
        index.setSnapshots(new SnapshotRecorder(snapshots));
    }

    @Test
    void aGitIndexBeginsASnapshotAtHeadAndMarksItReadyAfterTheWork() {
        when(vcs.headSha(anyString())).thenReturn("abc123");
        when(snapshots.begin("r", "abc123", null)).thenReturn(snap("s1", "abc123"));

        index.index("r", tmp.toString());

        InOrder order = inOrder(snapshots, digests);
        order.verify(snapshots).begin("r", "abc123", null);
        order.verify(digests).saveIndexGeneration(anyString(), org.mockito.ArgumentMatchers.anyInt());
        order.verify(snapshots).captureFiles("s1");
        order.verify(snapshots).captureSymbols("s1");
        order.verify(snapshots).markReady("s1");
    }

    @Test
    void everyBeginIsFollowedByAPruneToTheConfiguredKeep() {
        when(vcs.headSha(anyString())).thenReturn("abc123");
        when(snapshots.begin("r", "abc123", null)).thenReturn(snap("s1", "abc123"));

        index.index("r", tmp.toString());

        verify(snapshots).prune("r", 20);
    }

    @Test
    void aNonGitDirectoryRecordsNoSnapshot() {
        when(vcs.headSha(anyString())).thenReturn(null);

        index.index("r", tmp.toString());

        verify(snapshots, never()).begin(anyString(), anyString(), any());
    }

    @Test
    void anIndexThatThrowsMarksTheSnapshotFailedAndRethrowsTheOriginal() {
        when(vcs.headSha(anyString())).thenReturn("abc123");
        when(snapshots.begin("r", "abc123", null)).thenReturn(snap("s1", "abc123"));
        IllegalStateException boom = new IllegalStateException("db");
        doThrow(boom).when(digests).saveRepoRoot(anyString(), anyString());

        assertThatThrownBy(() -> index.index("r", tmp.toString())).isSameAs(boom);

        verify(snapshots).markFailed("s1");
        verify(snapshots, never()).markReady(anyString());
    }

    @Test
    void aCommitLandingDuringTheIndexMarksTheSnapshotFailedButTheIndexStillReturns() {
        when(vcs.headSha(anyString())).thenReturn("abc123", "def456");
        when(snapshots.begin("r", "abc123", null)).thenReturn(snap("s1", "abc123"));

        assertThat(index.index("r", tmp.toString()).repo()).isEqualTo("r");

        verify(snapshots).markFailed("s1");
        verify(snapshots, never()).markReady(anyString());
    }

    @Test
    void aCaptureFailureMarksTheSnapshotFailedAndIndexingStillReturns() {
        when(vcs.headSha(anyString())).thenReturn("abc123");
        when(snapshots.begin("r", "abc123", null)).thenReturn(snap("s1", "abc123"));
        doThrow(new IllegalStateException("capture")).when(snapshots).captureFiles("s1");

        assertThat(index.index("r", tmp.toString()).repo()).isEqualTo("r");

        verify(snapshots).markFailed("s1");
        verify(snapshots, never()).markReady(anyString());
    }

    @Test
    void aSymbolCaptureFailureMarksTheSnapshotFailedAndIndexingStillReturns() {
        when(vcs.headSha(anyString())).thenReturn("abc123");
        when(snapshots.begin("r", "abc123", null)).thenReturn(snap("s1", "abc123"));
        doThrow(new IllegalStateException("symbols")).when(snapshots).captureSymbols("s1");

        assertThat(index.index("r", tmp.toString()).repo()).isEqualTo("r");

        verify(snapshots).markFailed("s1");
        verify(snapshots, never()).markReady(anyString());
    }

    @Test
    void aFailingSnapshotStoreNeverBreaksIndexing() {
        when(vcs.headSha(anyString())).thenReturn("abc123");
        when(snapshots.begin(anyString(), anyString(), isNull())).thenThrow(new IllegalStateException("snap db"));

        assertThat(index.index("r", tmp.toString()).repo()).isEqualTo("r");
    }
}
