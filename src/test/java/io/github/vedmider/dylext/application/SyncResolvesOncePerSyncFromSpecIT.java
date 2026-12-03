package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Authored from agents/tester/FINDINGS.md F-065, not from any implementation. */
@SpringBootTest(properties = {"dylext.snapshots.async=false"})
class SyncResolvesOncePerSyncFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ImpactUseCase impact;
    @MockitoSpyBean
    private DigestStore store;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    @Test
    void aCommitTouchingManyFilesResolvesPendingEdgesOnceAndStillBindsCrossFileCalls(@TempDir Path dir)
            throws Exception {
        String repo = "f065";
        Files.writeString(dir.resolve("Seed.java"), "public class Seed { void s() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            clearInvocations(store);

            Files.writeString(dir.resolve("Callee.java"), "public class Callee { public void hot() {} }\n");
            for (int i = 0; i < 5; i++) {
                Files.writeString(dir.resolve("Caller" + i + ".java"),
                        "public class Caller" + i + " { void c(Callee x) { x.hot(); } }\n");
            }
            commit(git, "many");
            sync.sync(repo, dir.toString());

            verify(store, times(1)).resolvePendingEdges(eq(repo));
            assertThat(impact.impactOf(repo + ":Callee.java:Callee#hot()").callers())
                    .as("every caller added in the same sync is bound")
                    .hasSize(5);
        }
    }
}
