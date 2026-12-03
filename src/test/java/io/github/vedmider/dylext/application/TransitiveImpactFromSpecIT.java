package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.36-impact-depth.md, not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class TransitiveImpactFromSpecIT extends SharedPostgresTestBase {

    private static final String MAIN = "src/main/java/p/";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private ImpactUseCase impact;

    private static void write(Path dir, String rel, String body) throws Exception {
        Files.createDirectories(dir.resolve(rel).getParent());
        Files.writeString(dir.resolve(rel), "package p;\n" + body + "\n");
    }

    private String fixture(Path dir, String repo) throws Exception {
        write(dir, MAIN + "T.java", "public class T { public void hot() {} }");
        write(dir, MAIN + "A.java", "public class A { public void a(T t) { t.hot(); } }");
        write(dir, MAIN + "B.java", "public class B { public void b(A x) { x.a(null); } }");
        write(dir, MAIN + "C.java", "public class C { public void c(B x) { x.b(null); } }");
        write(dir, MAIN + "Cyc.java", "public class Cyc { void c1() { c2(); } void c2() { c1(); new T().hot(); } }");
        write(dir, "src/test/java/p/TTest.java", "public class TTest { void t() { new T().hot(); } }");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
        return repo + ":" + MAIN + "T.java:p.T#hot()";
    }

    private static Map<String, Evidence> bySymbol(AnalysisEnvelope env) {
        return ((AnalyzeImpactPayload) env.payload()).fullEvidence().stream().collect(Collectors.toMap(
                e -> SymbolUri.parse(e.subjectUri()).symbolPath(), Function.identity(), (a, b) -> a));
    }

    @Test
    void depthTwoReturnsCallersOfCallersWithDistance(@TempDir Path dir) throws Exception {
        String target = fixture(dir, "g36a");

        Map<String, Evidence> one = bySymbol(analyze.analyze(target, 100, 0, Verbosity.FULL, 1));
        assertThat(one).containsKey("p.A#a(T)").doesNotContainKey("p.B#b(A)");
        assertThat(one.get("p.A#a(T)").distance()).isEqualTo(1);

        Map<String, Evidence> two = bySymbol(analyze.analyze(target, 100, 0, Verbosity.FULL, 2));
        assertThat(two.get("p.B#b(A)").distance()).isEqualTo(2);
        assertThat(two.get("p.B#b(A)").category()).isEqualTo(EvidenceCategory.CALLER);
        assertThat(two.get("p.B#b(A)").certainty()).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
        assertThat(two).doesNotContainKey("p.C#c(B)");

        Map<String, Evidence> three = bySymbol(analyze.analyze(target, 100, 0, Verbosity.FULL, 3));
        assertThat(three.get("p.C#c(B)").distance()).isEqualTo(3);
        assertThat(three).doesNotContainKey("p.T#hot()");
    }

    @Test
    void cyclesTerminate(@TempDir Path dir) throws Exception {
        String target = fixture(dir, "g36b");

        List<Evidence> rows = ((AnalyzeImpactPayload) analyze.analyze(target, 100, 0, Verbosity.FULL, 3).payload())
                .fullEvidence();

        assertThat(rows.stream().map(Evidence::subjectUri)).doesNotHaveDuplicates();
        Map<String, Evidence> by = rows.stream().collect(Collectors.toMap(
                e -> SymbolUri.parse(e.subjectUri()).symbolPath(), Function.identity()));
        assertThat(by.get("p.Cyc#c2()").distance()).isEqualTo(1);
        assertThat(by.get("p.Cyc#c1()").distance()).isEqualTo(2);
    }

    @Test
    void callerCountIncludesTestCallers(@TempDir Path dir) throws Exception {
        String target = fixture(dir, "g36c");

        AnalyzeImpactPayload p = (AnalyzeImpactPayload) analyze.analyze(target, 1, 0, Verbosity.COMPACT, 1).payload();

        List<String> callers = impact.impactOf(target).callers();
        assertThat(callers).contains("g36c:src/test/java/p/TTest.java:p.TTest#t()");
        assertThat(p.callerCount()).isEqualTo(callers.size());
    }

    @Test
    void aDepthOutsideOneToThreeIsRejected(@TempDir Path dir) throws Exception {
        String target = fixture(dir, "g36d");

        assertThatThrownBy(() -> analyze.analyze(target, 10, 0, Verbosity.COMPACT, 4))
                .hasMessageContaining("depth");
    }
}
