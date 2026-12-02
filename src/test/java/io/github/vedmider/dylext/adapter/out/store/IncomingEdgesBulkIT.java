package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.GraphReader;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** F-046: the one-query bulk read answers exactly what the per-id reads answer, globally and per snapshot. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class IncomingEdgesBulkIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private DigestStore digests;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private JdbcTemplate jdbc;

    private static void assertSameAsPerId(GraphReader.Incoming bulk, GraphReader.Incoming perId, List<String> ids) {
        for (String id : ids) {
            assertThat(bulk.callersOf(id)).as("callers " + id).isEqualTo(perId.callersOf(id));
            assertThat(bulk.testsFor(id)).as("tests " + id).isEqualTo(perId.testsFor(id));
            assertThat(new HashSet<>(bulk.certaintiesOf(id))).as("certainties " + id)
                    .isEqualTo(new HashSet<>(perId.certaintiesOf(id)));
            assertThat(bulk.ambiguous().contains(id)).as("ambiguous " + id).isEqualTo(perId.ambiguous().contains(id));
        }
    }

    @Test
    void bulkIncomingEqualsPerIdReadsForTheLiveIndexAndASnapshot(@TempDir Path dir) throws Exception {
        String repo = "bulk1";
        Files.createDirectories(dir.resolve("p"));
        Files.createDirectories(dir.resolve("test/p"));
        Files.writeString(dir.resolve("p/T.java"), "package p;\npublic class T {\n  public void hot() {}\n"
                + "  public void go(String s) {}\n  public void go(Integer i) {}\n}\n");
        Files.writeString(dir.resolve("p/A.java"), "package p;\npublic class A { private T t;\n"
                + "  void a() { new T().hot(); }\n  void b(T x, Object o) { x.go(o); } }\n");
        Files.writeString(dir.resolve("test/p/TTest.java"), "package p;\npublic class TTest {\n"
                + "  void t() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
        List<String> ids = jdbc.queryForList("SELECT id FROM symbols WHERE repo = ? AND file_path = 'p/T.java' "
                + "ORDER BY id", String.class, repo);
        assertThat(ids).hasSizeGreaterThan(3);

        GraphReader.Incoming bulk = digests.incoming(ids);
        assertThat(bulk.callers().values().stream().mapToInt(List::size).sum()).as("fixture has callers").isPositive();
        assertThat(bulk.tests()).as("fixture has a test caller").isNotEmpty();
        assertThat(bulk.ambiguous()).as("fixture has an ambiguous overload").isNotEmpty();
        assertSameAsPerId(bulk, GraphReader.Incoming.each(ids, digests::callersOf, digests::testsFor,
                digests::hasAmbiguousCallers, digests::incomingCertainties), ids);

        String sid = snapshots.latestReady(repo).orElseThrow().snapshotId();
        assertSameAsPerId(snapshots.incoming(sid, ids), GraphReader.Incoming.each(ids,
                id -> snapshots.callersOf(sid, id), id -> snapshots.testsFor(sid, id),
                id -> snapshots.hasAmbiguousCallers(sid, id), id -> snapshots.incomingCertainties(sid, id)), ids);
    }
}
