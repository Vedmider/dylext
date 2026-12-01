package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.analysis.UuidV7;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S1.2-analysis-evidence-store.md, not from any implementation. */
@Testcontainers
@SpringBootTest
class PgAnalysisStoreFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private AnalysisStore store;

    private static Evidence ev(String id, boolean initial) {
        return new Evidence(id, EvidenceCategory.CALLER, "repo://dylext/A.java#A.m()", "A.java",
                10, 20, "abc123", "dylext_ast", Freshness.VERIFIED, "void m() {}", 5, initial);
    }

    private static AnalysisResult result(String id, Instant expiresAt, List<Evidence> evidence) {
        return new AnalysisResult(id, "dylext", "abc123", "analyze_impact", 1000, 42,
                List.of(new OmittedEntry("caller", 3, List.of("e9"))),
                List.of(Limitation.UNRESOLVED_DYNAMIC_EDGES), expiresAt, evidence);
    }

    private String freshId() {
        return UuidV7.generate().toString();
    }

    @Test
    void saveThenFindRoundTripsResultAndAllEvidence() {
        String id = freshId();
        Instant exp = Instant.now().plus(1, ChronoUnit.HOURS);
        store.save(result(id, exp, List.of(ev("e1", true), ev("e2", false))));

        AnalysisResult got = store.find(id, Instant.now()).orElseThrow();
        assertThat(got.repoId()).isEqualTo("dylext");
        assertThat(got.workflow()).isEqualTo("analyze_impact");
        assertThat(got.tokensUsed()).isEqualTo(42);
        assertThat(got.omitted()).singleElement()
                .satisfies(o -> assertThat(o.category()).isEqualTo("caller"));
        assertThat(got.limitations()).containsExactly(Limitation.UNRESOLVED_DYNAMIC_EDGES);
        assertThat(got.evidence()).hasSize(2);
    }

    @Test
    void loadedEvidencePreservesEveryField() {
        String id = freshId();
        store.save(result(id, Instant.now().plus(1, ChronoUnit.HOURS), List.of(ev("e1", true))));

        Evidence e = store.findEvidence(id, List.of("e1"), Instant.now()).get(0);
        assertThat(e.category()).isEqualTo(EvidenceCategory.CALLER);
        assertThat(e.subjectUri()).isEqualTo("repo://dylext/A.java#A.m()");
        assertThat(e.repoPath()).isEqualTo("A.java");
        assertThat(e.startLine()).isEqualTo(10);
        assertThat(e.endLine()).isEqualTo(20);
        assertThat(e.revision()).isEqualTo("abc123");
        assertThat(e.sourceProvider()).isEqualTo("dylext_ast");
        assertThat(e.freshness()).isEqualTo(Freshness.VERIFIED);
        assertThat(e.content()).isEqualTo("void m() {}");
        assertThat(e.tokenCost()).isEqualTo(5);
        assertThat(e.includedInInitialResponse()).isTrue();
    }

    @Test
    void expiredResultIsNotReturned() {
        String id = freshId();
        Instant exp = Instant.now().minus(1, ChronoUnit.MINUTES);
        store.save(result(id, exp, List.of(ev("e1", true))));
        assertThat(store.find(id, Instant.now())).isEmpty();
        assertThat(store.findEvidence(id, List.of("e1"), Instant.now())).isEmpty();
    }

    @Test
    void findEvidenceReturnsRequestedInOrderSkippingUnknown() {
        String id = freshId();
        store.save(result(id, Instant.now().plus(1, ChronoUnit.HOURS),
                List.of(ev("e1", true), ev("e2", false))));

        assertThat(store.findEvidence(id, List.of("e2", "eX", "e1"), Instant.now()))
                .extracting(Evidence::evidenceId).containsExactly("e2", "e1");
    }

    @Test
    void findEvidenceWithEmptyIdsIsEmpty() {
        String id = freshId();
        store.save(result(id, Instant.now().plus(1, ChronoUnit.HOURS), List.of(ev("e1", true))));
        assertThat(store.findEvidence(id, List.of(), Instant.now())).isEmpty();
    }

    @Test
    void unknownAnalysisIsEmpty() {
        assertThat(store.find(freshId(), Instant.now())).isEmpty();
    }

    @Test
    void sweepExpiredDeletesOnlyExpiredAndCascadesEvidence() {
        String live = freshId();
        String dead = freshId();
        store.save(result(live, Instant.now().plus(1, ChronoUnit.HOURS), List.of(ev("e1", true))));
        store.save(result(dead, Instant.now().minus(1, ChronoUnit.HOURS), List.of(ev("e1", true))));

        assertThat(store.sweepExpired(Instant.now())).isGreaterThanOrEqualTo(1);
        assertThat(store.find(live, Instant.now())).isPresent();
        assertThat(store.find(dead, Instant.now())).isEmpty();
    }

    @Test
    void enforceRingKeepsNewestAndDeletesTheRest() {
        Instant exp = Instant.now().plus(1, ChronoUnit.HOURS);
        String a = freshId();
        String b = freshId();
        String c = freshId();
        store.save(result(a, exp, List.of(ev("e1", true))));
        store.save(result(b, exp, List.of(ev("e1", true))));
        store.save(result(c, exp, List.of(ev("e1", true))));

        assertThat(store.enforceRing(1)).isGreaterThanOrEqualTo(2);
        assertThat(store.find(c, Instant.now())).isPresent();
        assertThat(store.find(a, Instant.now())).isEmpty();
        assertThat(store.find(b, Instant.now())).isEmpty();
    }

    @Test
    void notIncludedEvidenceIsStillRetrievable() {
        String id = freshId();
        store.save(result(id, Instant.now().plus(1, ChronoUnit.HOURS), List.of(ev("e2", false))));
        assertThat(store.findEvidence(id, List.of("e2"), Instant.now()))
                .singleElement().satisfies(e -> assertThat(e.includedInInitialResponse()).isFalse());
    }
}
