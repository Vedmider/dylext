package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S2.13-supertype-edges.md, not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SupertypeEdgesFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private ImpactUseCase impact;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private JdbcTemplate jdbc;

    private void fixture(Path dir, String repo, int extraImpls) throws Exception {
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/Port.java"), "package p;\npublic interface Port { String fetch(String q); }\n");
        Files.writeString(dir.resolve("p/Wide.java"), "package p;\npublic interface Wide extends Port {}\n");
        Files.writeString(dir.resolve("p/Base.java"), "package p;\npublic abstract class Base {}\n");
        Files.writeString(dir.resolve("p/Impl.java"), "package p;\npublic class Impl extends Base implements Port {\n"
                + "  public String fetch(String q) { return q; } }\n");
        Files.writeString(dir.resolve("p/Holder.java"), "package p;\npublic class Holder { private Port port;\n"
                + "  void use(Port p) {}\n  String go(String q) { return port.fetch(q); } }\n");
        for (int i = 0; i < extraImpls; i++) {
            Files.writeString(dir.resolve("p/Other" + i + ".java"), "package p;\npublic class Other" + i
                    + " implements Port { public String fetch(String q) { return q; } }\n");
        }
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
    }

    private String edgeType(String repo, String src, String dstName) {
        return jdbc.queryForObject("SELECT edge_type || '/' || impact_certainty FROM edges WHERE repo = ? "
                + "AND src_id = ? AND dst_name = ? AND kind = 'supertype'", String.class, repo, src, dstName);
    }

    @Test
    void supertypeEdgesAreStoredAsImplementsOrExtends(@TempDir Path dir) throws Exception {
        String repo = "sup1";
        fixture(dir, repo, 0);
        assertThat(edgeType(repo, repo + ":p/Impl.java:p.Impl", "Port")).isEqualTo("IMPLEMENTS/potential");
        assertThat(edgeType(repo, repo + ":p/Impl.java:p.Impl", "Base")).isEqualTo("EXTENDS/potential");
        assertThat(edgeType(repo, repo + ":p/Wide.java:p.Wide", "Port")).isEqualTo("EXTENDS/potential");
    }

    @Test
    void usersOfTheInterfaceAreViaInterfaceRowsOfTheImplementation(@TempDir Path dir) throws Exception {
        String repo = "sup2";
        fixture(dir, repo, 0);
        String implId = repo + ":p/Impl.java:p.Impl";

        AnalyzeImpactPayload p = (AnalyzeImpactPayload) analyze.analyze(implId, 20, 0, Verbosity.FULL).payload();

        List<String> via = p.fullEvidence().stream().filter(e -> e.category() == EvidenceCategory.VIA_INTERFACE)
                .map(Evidence::subjectUri).map(SymbolUri::toId).toList();
        assertThat(via).contains(repo + ":p/Holder.java:p.Holder#port", repo + ":p/Holder.java:p.Holder#use(Port)");
        assertThat(p.effectiveCertainty()).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);

        String sid = snapshots.latestReady(repo).orElseThrow().snapshotId();
        assertThat(impact.impactOf(implId, 0, GraphReaders.snapshot(snapshots, sid)).viaInterface())
                .containsExactlyInAnyOrderElementsOf(impact.impactOf(implId).viaInterface());
    }

    @Test
    void anInterfaceWithMoreThanThreeImplementationsContributesNothing(@TempDir Path dir) throws Exception {
        String repo = "sup3";
        fixture(dir, repo, 3);
        assertThat(impact.impactOf(repo + ":p/Impl.java:p.Impl").viaInterface()).isEmpty();
    }

    @Test
    void anInterfaceListsItsImplementersAsCallers(@TempDir Path dir) throws Exception {
        String repo = "sup4";
        fixture(dir, repo, 0);
        assertThat(impact.impactOf(repo + ":p/Port.java:p.Port").callers()).contains(repo + ":p/Impl.java:p.Impl");
    }
}
