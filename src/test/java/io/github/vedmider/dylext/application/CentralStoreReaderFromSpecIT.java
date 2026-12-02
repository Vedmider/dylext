package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.adapter.in.mcp.McpDispatcher;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S4.10-central-store-reader.md. */
@SpringBootTest(properties = {"dylext.store.role=reader", "dylext.snapshots.async=false",
        "dylext.sync.worktree-overlay=true", "dylext.freshness.worktree-interval=0"})
class CentralStoreReaderFromSpecIT extends SharedPostgresTestBase {

    private static final String HOT = "rd1:T.java:T#hot()";

    @Autowired
    private IndexUseCase index;
    @Autowired
    private McpDispatcher mcp;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private ImpactUseCase impact;
    @Autowired
    private DigestStore store;
    @Autowired
    private SnapshotBackfill backfill;
    @Autowired
    private DeferredReopenWorker reopen;

    @TempDir
    Path dir;

    private String commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        return git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call().getName();
    }

    private AnalysisEnvelope analyzeHot() {
        return analyze.analyze(HOT, 20, 0, Verbosity.COMPACT);
    }

    @Test
    void aReaderQueriesTheSharedIndexButNeverWritesItAndFlagsALocalCheckoutThatMovedOn() throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("C.java"), "public class C { void c() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            String c1 = commit(git, "one");
            index.index("rd1", dir.toString());   // stands in for the owner that maintains the shared store

            String rejected = mcp.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":"
                    + "\"sync\",\"arguments\":{\"repo\":\"rd1\",\"root\":\"" + dir + "\"}}}");
            assertThat(rejected).contains("-32602").contains("read-only replica");
            assertThat(mcp.handle("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":"
                    + "\"index\",\"arguments\":{\"repo\":\"rd1\",\"root\":\"" + dir + "\"}}}")).contains("read-only replica");

            assertThat(analyzeHot().limitations()).doesNotContain(Limitation.STALENESS_UNVERIFIED);

            Files.writeString(dir.resolve("D.java"), "public class D { void d() { new T().hot(); } }\n");
            assertThat(impact.impactOf(HOT, 0).callers()).noneMatch(c -> c.contains("D.java"));

            commit(git, "two");
            assertThat(analyzeHot().limitations()).contains(Limitation.STALENESS_UNVERIFIED);
            assertThat(store.repoCursor("rd1")).contains(c1);
            assertThat(impact.impactOf(HOT, 0).callers()).noneMatch(c -> c.contains("D.java"));

            assertThat(backfill.run()).isZero();
            assertThat(reopen.drainOnce()).isZero();
        }
    }
}
