package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import io.github.vedmider.dylext.SharedPostgresTestBase;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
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
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S2.12-references-type-edges.md, not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ReferencesTypeEdgesFromSpecIT extends SharedPostgresTestBase {


    @Autowired
    private AnalysisStore analysisStore;
    @Autowired
    private SyncUseCase sync;
    @Autowired
    private DigestStore digests;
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

    private Path fixture(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("a"));
        Files.createDirectories(dir.resolve("b"));
        Files.writeString(dir.resolve("a/Model.java"), "package a;\npublic class Model {\n"
                + "  public Model() {}\n  public String name() { return \"\"; } }\n");
        Files.writeString(dir.resolve("a/Twin.java"), "package a;\npublic class Twin {}\n");
        Files.writeString(dir.resolve("b/Twin.java"), "package b;\npublic class Twin {}\n");
        Files.writeString(dir.resolve("a/Shape.java"), "package a;\npublic interface Shape {}\n");
        Files.writeString(dir.resolve("a/Svc.java"), "package a;\nimport java.util.List;\n"
                + "public class Svc {\n"
                + "  private Model held;\n"
                + "  void take(Model m) {}\n"
                + "  Model give() { return null; }\n"
                + "  void local() { Model x = null; }\n"
                + "  void generic(List<Model> ms) {}\n"
                + "  void shape(Shape s) {}\n"
                + "  void twinLocal(Twin t) {}\n}\n");
        Files.writeString(dir.resolve("b/Other.java"), "package b;\nimport a.Twin;\n"
                + "public class Other { void twinImported(Twin t) {} }\n");
        return dir;
    }

    private Map<String, Object> typeEdge(String repo, String srcLike, String dstName) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT dst_id, edge_type, resolution_status, "
                + "impact_certainty, confidence, ambiguous FROM edges WHERE repo = ? AND src_id LIKE ? AND dst_name = ? "
                + "AND edge_type = 'REFERENCES_TYPE'", repo, "%" + srcLike + "%", dstName);
        assertThat(rows).as(srcLike + " -> " + dstName).hasSize(1);
        return rows.get(0);
    }

    @Test
    void everyKindOfTypeUseYieldsOnePotentialEdgeBoundToTheTypeNotItsConstructor(@TempDir Path dir)
            throws Exception {
        String repo = "rt1";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        String model = repo + ":a/Model.java:a.Model";
        for (String src : List.of("Svc#held", "Svc#take", "Svc#give", "Svc#local", "Svc#generic")) {
            Map<String, Object> e = typeEdge(repo, src, "Model");
            assertThat(e).containsEntry("dst_id", model).containsEntry("resolution_status", "resolved_concrete")
                    .containsEntry("impact_certainty", "potential");
            assertThat(String.valueOf(e.get("ambiguous"))).as("boolean false on Postgres, 0 on SQLite").isIn("false", "0");
            assertThat(((Number) e.get("confidence")).doubleValue()).isCloseTo(0.6, org.assertj.core.data.Offset.offset(1e-6));
        }
        assertThat(typeEdge(repo, "Svc#shape", "Shape")).containsEntry("resolution_status", "resolved_interface");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND edge_type = 'REFERENCES_TYPE' "
                + "AND dst_name IN ('String','List','Svc')", Integer.class, repo)).isZero();
    }

    @Test
    void sameNamedTypesAreDisambiguatedByImportAndPackageWithoutFanOut(@TempDir Path dir) throws Exception {
        String repo = "rt2";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        assertThat(typeEdge(repo, "Svc#twinLocal", "Twin")).containsEntry("dst_id", repo + ":a/Twin.java:a.Twin");
        assertThat(typeEdge(repo, "Other#twinImported", "Twin")).containsEntry("dst_id", repo + ":a/Twin.java:a.Twin");
    }

    @Test
    void aTypeUsedOnlyAsAParameterHasTheMethodInItsBlastRadiusAsPotentialImpact(@TempDir Path dir)
            throws Exception {
        String repo = "rt3";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        String shape = repo + ":a/Shape.java:a.Shape";
        AnalyzeImpactPayload p = (AnalyzeImpactPayload) analyze.analyze(shape, 20, 0, Verbosity.COMPACT).payload();
        assertThat(p.effectiveCertainty()).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
        assertThat(digests.callersOf(shape)).containsExactly(repo + ":a/Svc.java:a.Svc#shape(Shape)");
        assertThat(digests.calleesOf(repo + ":a/Svc.java:a.Svc#shape(Shape)")).isEmpty();
    }

    @Test
    void aTypeAddedLaterBindsTheExistingTypeReference(@TempDir Path dir) throws Exception {
        String repo = "rt4";
        Files.writeString(dir.resolve("U.java"), "public class U { void u(Later l) {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            assertThat(typeEdge(repo, "U#u", "Later")).containsEntry("impact_certainty", "speculative")
                    .containsEntry("resolution_status", "unresolved_external");
            Files.writeString(dir.resolve("Later.java"), "public class Later {}\n");
            commit(git, "two");
            sync.sync(repo, dir.toString());
        }
        assertThat(typeEdge(repo, "U#u", "Later")).containsEntry("dst_id", repo + ":Later.java:Later")
                .containsEntry("impact_certainty", "potential");
    }

    @Test
    void snapshotEdgesEqualGlobalEdgesWithTypeReferences(@TempDir Path dir) throws Exception {
        String repo = "rt5";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        String sid = snapshots.latestReady(repo).orElseThrow().snapshotId();
        List<String> global = jdbc.queryForList("SELECT src_id || '>' || dst_name || '>' || edge_type || '>' || "
                + "COALESCE(dst_id,'-') FROM edges WHERE repo = ? ORDER BY 1", String.class, repo);
        List<String> snap = jdbc.queryForList("SELECT x.src_id || '>' || x.dst_name || '>' || x.edge_type || '>' || "
                + "COALESCE(x.dst_id,'-') FROM snapshot_edge_files f JOIN edge_sets x ON x.set_hash = f.set_hash "
                + "WHERE f.snapshot_id = ? ORDER BY 1", String.class, sid);
        assertThat(global).anyMatch(s -> s.contains(">REFERENCES_TYPE>"));
        assertThat(snap).isEqualTo(global);
    }

    /** Authored from specs/S5.28-sidecar-type-references.md (UC-G28.2, UC-G28.5). */
    @Test
    void typeOnlyUsersAreTypeRefRowsAndDoNotDowngradeConfirmedCallers(@TempDir Path dir) throws Exception {
        String repo = "rt9";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            Files.writeString(dir.resolve("a/Caller.java"), "package a;\npublic class Caller {\n"
                    + "  String use() { return new Model().name(); } }\n");
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        var env = analyze.analyze(repo + ":a/Model.java:a.Model", 100, 0,
                io.github.vedmider.dylext.domain.analysis.Verbosity.FULL);
        var rows = ((io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload) env.payload()).evidence();
        String text = String.valueOf(rows);

        assertThat(text).contains("category=TYPE_REF");
        assertThat(rows.stream().map(String::valueOf).filter(r -> r.contains("Svc#take")).findFirst().orElse(""))
                .as("a parameter-only user is a type_ref row").contains("category=TYPE_REF");
        assertThat(rows.stream().map(String::valueOf).filter(r -> r.contains("Caller#use")).findFirst().orElse(""))
                .as("a calling user stays a caller").contains("category=CALLER");
        assertThat(((io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload) env.payload()).certainty())
                .as("type refs do not downgrade the confirmed calls (confirmed is omitted on the wire)").isNull();
        var stored = analysisStore.find(env.analysisId(), Instant.now()).orElseThrow().evidence();
        assertThat(stored.stream().filter(e -> e.subjectUri().contains("Svc#take")).findFirst().orElseThrow().certainty())
                .as("S5.29 UC-G29.4: per-item certainty is persisted")
                .isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
        assertThat(stored.stream().filter(e -> e.subjectUri().contains("Caller#use")).findFirst().orElseThrow().certainty())
                .isEqualTo(ImpactCertainty.CONFIRMED);
    }

    /** Authored from specs/S5.28-sidecar-type-references.md (UC-G28.4). */
    @Test
    void onDemandImportsBindTheSamePackageFirstThenTheUniqueImportedType(@TempDir Path dir) throws Exception {
        String repo = "rt10";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            Files.createDirectories(dir.resolve("c"));
            Files.writeString(dir.resolve("b/Star.java"), "package b;\nimport a.*;\n"
                    + "public class Star { void own(Twin t) {} }\n");
            Files.writeString(dir.resolve("c/Far.java"), "package c;\nimport a.*;\n"
                    + "public class Far { void imported(Twin t) {} void other(Model m) {} }\n");
            commit(git, "one");
            sync.sync(repo, dir.toString());
        }
        assertThat(typeEdge(repo, "Star#own", "Twin")).containsEntry("dst_id", repo + ":b/Twin.java:b.Twin");
        assertThat(typeEdge(repo, "Far#imported", "Twin")).containsEntry("dst_id", repo + ":a/Twin.java:a.Twin");
        assertThat(typeEdge(repo, "Far#other", "Model")).containsEntry("dst_id", repo + ":a/Model.java:a.Model");
    }
}
