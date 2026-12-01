package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.IndexGeneration;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.8-relationship-dimensions.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = "dylext.snapshots.async=false")
class RelationshipDimensionsFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private Map<String, Object> edge(String repo, String srcLike, String dstName) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT edge_type, resolution_status, impact_certainty, "
                + "provider, provider_version, confidence FROM edges WHERE repo = ? AND src_id LIKE ? AND dst_name = ? "
                + "ORDER BY impact_certainty DESC LIMIT 1", repo, "%" + srcLike + "%", dstName);
        assertThat(rows).as(srcLike + " -> " + dstName).isNotEmpty();
        return rows.get(0);
    }

    private Path fixture(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/Port.java"), "package p;\npublic interface Port { String fetch(String q); }\n");
        Files.writeString(dir.resolve("p/Impl.java"), "package p;\npublic class Impl implements Port {\n"
                + "  public String fetch(String q) { return q; } }\n");
        Files.writeString(dir.resolve("p/T.java"), "package p;\npublic class T {\n  public void hot() {}\n"
                + "  public void go(String s) {}\n  public void go(Integer i) {}\n}\n");
        Files.writeString(dir.resolve("p/Hook.java"), "package p;\npublic interface Hook { void onEvent(); }\n");
        Files.writeString(dir.resolve("p/Fire.java"), "package p;\npublic class Fire { private Hook hook;\n"
                + "  void fire() { hook.onEvent(); } }\n");
        Files.writeString(dir.resolve("p/Use.java"), "package p;\nimport java.util.List;\npublic class Use {\n"
                + "  private Port port;\n"
                + "  void direct() { new T().hot(); }\n"
                + "  void viaPort(String q) { port.fetch(q); }\n"
                + "  void overload(T t, Object o) { t.go(o); }\n"
                + "  void external() { List.of(1); }\n"
                + "  void dynamic() { mystery(); }\n}\n");
        return dir;
    }

    @Test
    void everyEdgeCarriesFourIndependentDimensions(@TempDir Path dir) throws Exception {
        String repo = "dims1";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        Map<String, Object> direct = edge(repo, "Use#direct", "hot");
        assertThat(direct).containsEntry("edge_type", "CALLS").containsEntry("resolution_status", "resolved_concrete")
                .containsEntry("impact_certainty", "direct").containsEntry("provider", "dylext_ast")
                .containsEntry("provider_version", "gen-" + IndexGeneration.CURRENT);
        assertThat(((Number) direct.get("confidence")).doubleValue()).isEqualTo(1.0);
        assertThat(jdbc.queryForMap("SELECT resolution_status, impact_certainty FROM edges WHERE repo = ? "
                + "AND src_id LIKE '%Use#viaPort%' AND dst_id LIKE '%Port#fetch%'", repo))
                .containsEntry("resolution_status", "resolved_interface").containsEntry("impact_certainty", "potential");
        assertThat(edge(repo, "Use#overload", "go")).containsEntry("resolution_status", "resolved_concrete")
                .containsEntry("impact_certainty", "potential");
        assertThat(edge(repo, "Use#external", "of")).containsEntry("resolution_status", "unresolved_external")
                .containsEntry("impact_certainty", "speculative");
        assertThat(edge(repo, "Use#dynamic", "mystery")).containsEntry("resolution_status", "unresolved_dynamic")
                .containsEntry("impact_certainty", "speculative");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND (resolution_status IS NULL "
                + "OR impact_certainty IS NULL)", Integer.class, repo)).isZero();
    }

    @Test
    void analyzeImpactProjectsTheWorstIncomingCertaintyAndSnapshotsCarryTheDimensions(@TempDir Path dir)
            throws Exception {
        String repo = "dims2";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        String hot = repo + ":p/T.java:p.T#hot()";
        String portFetch = repo + ":p/Port.java:p.Port#fetch(String)";

        assertThat(((AnalyzeImpactPayload) analyze.analyze(hot, 20, 0, Verbosity.COMPACT).payload()).effectiveCertainty())
                .isEqualTo(io.github.vedmider.dylext.domain.analysis.ImpactCertainty.CONFIRMED);
        assertThat(((AnalyzeImpactPayload) analyze.analyze(portFetch, 20, 0, Verbosity.COMPACT).payload())
                .effectiveCertainty()).isEqualTo(io.github.vedmider.dylext.domain.analysis.ImpactCertainty.POTENTIAL_IMPACT);

        String onEvent = repo + ":p/Hook.java:p.Hook#onEvent()";
        assertThat(jdbc.queryForObject("SELECT bool_or(ambiguous) FROM edges WHERE dst_id = ?", Boolean.class, onEvent))
                .as("fixture: the interface call must not be an ambiguous fan-out").isFalse();
        assertThat(((AnalyzeImpactPayload) analyze.analyze(onEvent, 20, 0, Verbosity.COMPACT).payload())
                .effectiveCertainty()).isEqualTo(io.github.vedmider.dylext.domain.analysis.ImpactCertainty.POTENTIAL_IMPACT);

        String sid = snapshots.latestReady(repo).orElseThrow().snapshotId();
        List<String> global = jdbc.queryForList("SELECT src_id || '>' || dst_name || '>' || resolution_status || '>' || "
                + "impact_certainty FROM edges WHERE repo = ? ORDER BY 1", String.class, repo);
        List<String> snap = jdbc.queryForList("SELECT x.src_id || '>' || x.dst_name || '>' || x.resolution_status || "
                + "'>' || x.impact_certainty FROM snapshot_edge_files f JOIN edge_sets x ON x.set_hash = f.set_hash "
                + "WHERE f.snapshot_id = ? ORDER BY 1", String.class, sid);
        assertThat(snap).isEqualTo(global);
    }

    @Test
    void aNewImplementationAppearingReclassifiesTheAffectedEdge(@TempDir Path dir) throws Exception {
        String repo = "dims3";
        Files.writeString(dir.resolve("U.java"), "public class U { void u() { Later.go(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            assertThat(edge(repo, "U#u", "go")).containsEntry("impact_certainty", "speculative");
            Files.writeString(dir.resolve("Later.java"), "public class Later { public static void go() {} }\n");
            commit(git, "two");
            sync.sync(repo, dir.toString());
        }
        assertThat(edge(repo, "U#u", "go")).containsEntry("resolution_status", "resolved_concrete")
                .containsEntry("impact_certainty", "direct");
    }

    @Autowired
    private SnapshotBackfill backfill;

    @Test
    void edgesFromBeforeTheMigrationAreClassifiedAtStartupBackfill(@TempDir Path dir) throws Exception {
        String repo = "dims4";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        jdbc.update("UPDATE edges SET resolution_status = NULL, impact_certainty = NULL WHERE repo = ?", repo);

        backfill.run();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND resolution_status IS NULL",
                Integer.class, repo)).isZero();
    }
}
