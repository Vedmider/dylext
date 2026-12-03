package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.36-impact-depth.md, not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class EvidencePagingFromSpecIT extends SharedPostgresTestBase {

    private static final int CALLERS = 130;

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private GetEvidenceUseCase evidence;

    private String fixture(Path dir, String repo) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        StringBuilder many = new StringBuilder("public class Many {\n");
        for (int i = 0; i < CALLERS; i++) {
            many.append("  void m").append(i).append("(T t) { t.hot(); }\n");
        }
        Files.writeString(dir.resolve("Many.java"), many.append("}\n").toString());
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
        return repo + ":T.java:T#hot()";
    }

    private static OmittedEntry callers(AnalysisEnvelope env) {
        return env.omitted().stream().filter(o -> o.category().equals("caller")).findFirst().orElseThrow();
    }

    @Test
    void beyondTheCapIsPageable(@TempDir Path dir) throws Exception {
        AnalysisEnvelope env = analyze.analyze(fixture(dir, "g36p"), 20, 0, Verbosity.COMPACT, 1);

        assertThat(env.omitted()).noneMatch(o -> o.category().endsWith("_unpersisted"));
        OmittedEntry omitted = callers(env);
        assertThat(omitted.count()).isEqualTo(CALLERS - 20);
        assertThat(omitted.evidenceIds()).hasSize(100);
        assertThat(omitted.more()).isEqualTo("e121..e130");

        AnalysisEnvelope page = evidence.getEvidence(env.analysisId(), List.of(omitted.more()), 0);
        GetEvidencePayload p = (GetEvidencePayload) page.payload();
        assertThat(p.evidence()).hasSize(10);
        assertThat(p.evidence()).allSatisfy(e -> assertThat(e.content()).contains("T t"));
        assertThat(p.missing()).isEmpty();
    }

    @Test
    void aRangeOfMoreThanOneHundredIdsIsRejected(@TempDir Path dir) throws Exception {
        AnalysisEnvelope env = analyze.analyze(fixture(dir, "g36q"), 20, 0, Verbosity.COMPACT, 1);

        assertThatThrownBy(() -> evidence.getEvidence(env.analysisId(), List.of("e1..e101"), 0))
                .hasMessageContaining("at most 100");
    }
}
