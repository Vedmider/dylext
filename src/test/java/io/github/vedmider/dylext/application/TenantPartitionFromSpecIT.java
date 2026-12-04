package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.SessionUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.30-store-operations.md (UC-G30.3), not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class TenantPartitionFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SessionUseCase sessions;
    @Autowired
    private LedgerUseCase ledger;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private GetEvidenceUseCase evidence;
    @Autowired
    private SyncUseCase sync;

    private static void as(String principal) {
        MDC.put("principal", principal);
    }

    @AfterEach
    void clear() {
        MDC.remove("principal");
    }

    @Test
    void callersDoNotSeeEachOthersSessions() {
        as("alice");
        String id = sessions.start("alice's task").id();

        as("bob");
        assertThat(sessions.recall(id)).isEmpty();
        assertThat(sessions.list(null, null, null, 50)).noneMatch(h -> h.id().equals(id));

        as("alice");
        assertThat(sessions.recall(id)).isPresent();
    }

    @Test
    void ledgerTotalsArePerCaller() {
        as("alice");
        ledger.recordTokens(null, "outline", 10, 100);
        ledger.recordTokens(null, "outline", 10, 100);
        as("bob");
        ledger.recordTokens(null, "outline", 5, 50);

        assertThat(ledger.totals().calls()).isEqualTo(1);
        as("alice");
        assertThat(ledger.totals().calls()).isEqualTo(2);
    }

    @Test
    void anAnalysisIsDrillableOnlyByItsCaller(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync("tp", dir.toString());
        as("alice");
        AnalysisEnvelope e = analyze.analyze("tp:T.java:T#hot()", 20, 0, Verbosity.COMPACT);

        as("bob");
        assertThatThrownBy(() -> evidence.getEvidence(e.analysisId(), List.of("e1"), 0))
                .hasMessageContaining("unknown or expired");
        as("alice");
        assertThat(evidence.getEvidence(e.analysisId(), List.of("e1"), 0).analysisId()).isEqualTo(e.analysisId());
    }
}
