package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ExplainSymbolPayload;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.PrepareContextPayload;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.4-shared-impact-projection.md (UC-G4.1-G4.4). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ViaInterfaceInAllWorkflowsFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private ExplainSymbolUseCase explain;
    @Autowired
    private PrepareContextUseCase prepare;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Files.createDirectories(dir.resolve(path).getParent());
        Files.writeString(dir.resolve(path), text);
    }

    private void index(String repo) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
    }

    private void interfaceFixture(String repo) throws Exception {
        write("p/Store.java", "package p;\npublic interface Store { void put(String k); }\n");
        write("p/PgStore.java", "package p;\npublic class PgStore implements Store {\n"
                + "  public void put(String k) {}\n  public int size() { return 0; } }\n");
        write("p/Caller.java", "package p;\npublic class Caller { private final Store store;\n"
                + "  public Caller(Store store) { this.store = store; }\n  public void run() { store.put(\"a\"); } }\n");
        write("p/Direct.java", "package p;\npublic class Direct { public int go() { return new PgStore().size(); } }\n");
        index(repo);
    }

    private static List<String> cats(List<Evidence> rows, EvidenceCategory cat) {
        return rows.stream().filter(e -> e.category() == cat).map(Evidence::subjectUri).toList();
    }

    @Test
    void explainAndPrepareShowTheSameInterfaceUsersAsAnalyze() throws Exception {
        interfaceFixture("vi1");
        String id = "vi1:p/PgStore.java:p.PgStore";

        List<Evidence> a = ((AnalyzeImpactPayload) analyze.analyze(id, 20, 0, Verbosity.FULL).payload()).fullEvidence();
        List<Evidence> e = ((ExplainSymbolPayload) explain.explain(id, 20, 0, Verbosity.FULL).payload()).fullEvidence();
        List<Evidence> p = ((PrepareContextPayload) prepare.prepare("vi1", "PgStore", 1, 0, Verbosity.FULL).payload())
                .fullEvidence();

        assertThat(cats(a, EvidenceCategory.VIA_INTERFACE)).as("analyze").isNotEmpty();
        assertThat(cats(e, EvidenceCategory.VIA_INTERFACE)).as("explain")
                .containsExactlyInAnyOrderElementsOf(cats(a, EvidenceCategory.VIA_INTERFACE));
        assertThat(cats(p, EvidenceCategory.VIA_INTERFACE)).as("prepare")
                .containsExactlyInAnyOrderElementsOf(cats(a, EvidenceCategory.VIA_INTERFACE));
    }

    @Test
    void ambiguousOverloadGivesTheSameStatusAndLimitationInAllThreeTools() throws Exception {
        write("q/T.java", "package q;\npublic class T {\n  public void f(int a) {}\n  public void f(String a) {}\n}\n");
        write("q/U.java", "package q;\npublic class U { void u(Object o) { new T().f(null); } }\n");
        index("vi2");
        String id = "vi2:q/T.java:q.T#f(int)";

        AnalysisEnvelope a = analyze.analyze(id, 20, 0, Verbosity.COMPACT);
        AnalysisEnvelope e = explain.explain(id, 20, 0, Verbosity.COMPACT);
        assertThat(a.limitations()).as("fixture must be ambiguous").contains(Limitation.UNRESOLVED_DYNAMIC_EDGES);

        assertThat(e.status()).isEqualTo(a.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.limitations()).contains(Limitation.UNRESOLVED_DYNAMIC_EDGES);
    }

    @Test
    void limitationDetailIsTheSameInAllThreeTools() throws Exception {   // S5.14 UC-G14.3
        write("q/T.java", "package q;\npublic class T {\n  public void f(int a) {}\n  public void f(String a) {}\n}\n");
        write("q/U.java", "package q;\npublic class U { void u(Object o) { new T().f(null); } }\n");
        index("vi4");
        String id = "vi4:q/T.java:q.T#f(int)";

        Object a = analyze.analyze(id, 20, 0, Verbosity.COMPACT).limitationDetails();
        Object e = explain.explain(id, 20, 0, Verbosity.COMPACT).limitationDetails();

        assertThat(a).isEqualTo(e);
        assertThat(a.toString()).contains("ambiguousEdges=1").contains("vi4:q/U.java:q.U#u(Object)");
    }

    @Test
    void confirmedCallersAreKeptBeforeInterfaceUsersUnderBudget() throws Exception {
        interfaceFixture("vi3");
        String id = "vi3:p/PgStore.java:p.PgStore";
        int full = explain.explain(id, 20, 0, Verbosity.FULL).tokensUsed();

        AnalysisEnvelope tight = explain.explain(id, 20, full - 1, Verbosity.FULL);

        List<Evidence> shown = ((ExplainSymbolPayload) tight.payload()).fullEvidence();
        assertThat(cats(shown, EvidenceCategory.CALLER)).as("confirmed caller kept").isNotEmpty();
        assertThat(tight.omitted()).anySatisfy(o -> assertThat(o.category()).isIn("via_interface", "callee"));
    }
}
