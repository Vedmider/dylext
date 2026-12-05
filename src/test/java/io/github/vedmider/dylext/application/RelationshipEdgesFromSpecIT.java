package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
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

/** Authored from specs/S5.28-sidecar-type-references.md (part 3), not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class RelationshipEdgesFromSpecIT extends SharedPostgresTestBase {

    private static final String MAIN = "src/main/java/p/";
    private static final String API = "package p;\n@RequestMapping(\"/api\")\npublic class Api {\n"
            + "  @GetMapping(\"/x\")\n  public String x() { return \"\"; }\n}\n";
    private static final String PORT = "package p;\npublic interface Port {\n  String fetch(String q);\n}\n";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private ImpactUseCase impact;
    @Autowired
    private ReviewChangeUseCase review;
    @Autowired
    private JdbcTemplate jdbc;
    @TempDir
    Path dir;

    private void write(String rel, String text) throws Exception {
        Files.createDirectories(dir.resolve(rel).getParent());
        Files.writeString(dir.resolve(rel), text);
    }

    private void fixture(String repo) throws Exception {
        write(MAIN + "Port.java", PORT);
        write(MAIN + "Impl.java", "package p;\nimport lib.Ext;\npublic class Impl implements Port {\n"
                + "  @Override\n  public String fetch(String q) { return q; }\n}\n");
        write(MAIN + "Api.java", API);
        write("src/main/java/q/Thing.java", "package q;\npublic class Thing {}\n");
        write(MAIN + "Use.java", "package p;\nimport q.Thing;\npublic class Use {}\n");
        write("src/test/java/p/ImplTest.java", "package p;\nclass ImplTest {\n  void t() {}\n}\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync(repo, dir.toString());
    }

    private Map<String, Object> edge(String repo, String kind, String srcSuffix) {
        return jdbc.queryForMap("SELECT dst_id, dst_name, edge_type, resolution_status FROM edges WHERE repo = ? "
                + "AND kind = ? AND src_id LIKE ?", repo, kind, "%" + srcSuffix);
    }

    @Test
    void theFourRelationshipsAreStoredWithTheirEdgeTypeAndBinding() throws Exception {
        fixture("rel1");

        Map<String, Object> imports = edge("rel1", "imports", "Use.java:<module>");
        assertThat(imports.get("dst_id")).isEqualTo("rel1:src/main/java/q/Thing.java:q.Thing");
        assertThat(imports.get("edge_type")).isEqualTo("IMPORTS");
        assertThat(edge("rel1", "imports", "Impl.java:<module>").get("resolution_status"))
                .isEqualTo("unresolved_external");

        Map<String, Object> tests = edge("rel1", "tests", "p.ImplTest");
        assertThat(tests.get("dst_id")).isEqualTo("rel1:" + MAIN + "Impl.java:p.Impl");
        assertThat(tests.get("edge_type")).isEqualTo("TESTS");

        Map<String, Object> overrides = edge("rel1", "overrides", "p.Impl#fetch(String)");
        assertThat(overrides.get("dst_id")).isEqualTo("rel1:" + MAIN + "Port.java:p.Port#fetch(String)");
        assertThat(overrides.get("edge_type")).isEqualTo("OVERRIDES");

        Map<String, Object> endpoint = edge("rel1", "exposes_endpoint", "p.Api#x()");
        assertThat(endpoint.get("dst_name")).isEqualTo("GET /api/x");
        assertThat(endpoint.get("edge_type")).isEqualTo("EXPOSES_ENDPOINT");
        assertThat(endpoint.get("resolution_status")).isEqualTo("declared");
    }

    @Test
    void relationshipsAreNotCallGraphEdges() throws Exception {
        fixture("rel2");

        assertThat(impact.impactOf("rel2:" + MAIN + "Port.java:p.Port#fetch(String)").callers())
                .doesNotContain("rel2:" + MAIN + "Impl.java:p.Impl#fetch(String)");
        assertThat(impact.impactOf("rel2:src/main/java/q/Thing.java:q.Thing").callers())
                .doesNotContain("rel2:" + MAIN + "Use.java:<module>");
        assertThat(impact.impactOf("rel2:" + MAIN + "Impl.java:p.Impl").tests()).isEmpty();
    }

    @Test
    void analyzeImpactShowsNominalTestsAsPotentialAndListsRoutes() throws Exception {
        fixture("rel3");

        AnalyzeImpactPayload impl = (AnalyzeImpactPayload) analyze.analyze("rel3:" + MAIN + "Impl.java:p.Impl", 20, 0,
                Verbosity.FULL).payload();
        assertThat(impl.fullEvidence()).anySatisfy(e -> {
            assertThat(e.category()).isEqualTo(EvidenceCategory.TEST_REF);
            assertThat(SymbolUri.parse(e.subjectUri()).symbolPath()).isEqualTo("p.ImplTest");
            assertThat(e.certainty()).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
        });

        AnalyzeImpactPayload api = (AnalyzeImpactPayload) analyze.analyze("rel3:" + MAIN + "Api.java:p.Api", 20, 0,
                Verbosity.COMPACT).payload();
        assertThat(api.endpoints()).containsExactly("GET /api/x");
    }

    @Test
    void reviewFlagsUnupdatedOverridersAndChangedRoutes() throws Exception {
        fixture("rel4");
        write(MAIN + "Port.java", PORT.replace("fetch(String q)", "fetch(String q, int n)"));
        write(MAIN + "Api.java", API.replace("\"/x\"", "\"/y\""));

        ReviewChangePayload p = (ReviewChangePayload) review.review("rel4", null, null, List.of(), List.of(), 0)
                .payload();

        List<Finding> overrides = p.findings().stream().filter(f -> f.ruleId().equals("dylext.override_contract"))
                .toList();
        assertThat(overrides).as(p.findings().toString()).anySatisfy(f -> {
            assertThat(f.severity()).isEqualTo("high");
            assertThat(f.message()).contains("1 overriding method(s) of fetch");
        });
        assertThat(p.findings()).as(p.findings().toString()).anySatisfy(f -> {
            assertThat(f.ruleId()).isEqualTo("dylext.endpoint_changed");
            assertThat(f.severity()).isEqualTo("high");
            assertThat(f.message()).contains("GET /api/x -> GET /api/y");
        });
    }

    @Test
    void aHandlerSignatureChangeWithTheSameRouteIsAMediumEndpointFinding() throws Exception {
        fixture("rel5");
        write(MAIN + "Api.java", API.replace("public String x()", "public String x(int page)"));

        ReviewChangePayload p = (ReviewChangePayload) review.review("rel5", null, null, List.of(), List.of(), 0)
                .payload();

        assertThat(p.findings()).as(p.findings().toString()).anySatisfy(f -> {
            assertThat(f.ruleId()).isEqualTo("dylext.endpoint_changed");
            assertThat(f.severity()).isEqualTo("medium");
            assertThat(f.message()).contains("handler of GET /api/x changed its signature");
        });
    }

    @Test
    void aChangedFieldIsNeverAnOverrideContractFinding() throws Exception {
        fixture("rel6");
        write(MAIN + "Impl.java", "package p;\nimport lib.Ext;\npublic class Impl implements Port {\n"
                + "  int fetch = 2;\n  @Override\n  public String fetch(String q) { return q; }\n}\n");

        ReviewChangePayload p = (ReviewChangePayload) review.review("rel6", null, null, List.of(), List.of(), 0)
                .payload();

        assertThat(p.findings()).extracting(Finding::ruleId).doesNotContain("dylext.override_contract");
    }

    @Test
    void aBodyChangeOfAnOverriddenMethodIsNotAnOverrideContractFinding() throws Exception {
        write(MAIN + "Base.java", "package p;\npublic class Base {\n  public int run() { return 1; }\n}\n");
        write(MAIN + "Sub.java", "package p;\npublic class Sub extends Base {\n  @Override\n"
                + "  public int run() { return 2; }\n}\n");
        fixture("rel7");
        write(MAIN + "Base.java", "package p;\npublic class Base {\n  public int run() { return 3; }\n}\n");

        ReviewChangePayload p = (ReviewChangePayload) review.review("rel7", null, null, List.of(), List.of(), 0)
                .payload();

        assertThat(p.findings()).extracting(Finding::ruleId).doesNotContain("dylext.override_contract");
    }
}
