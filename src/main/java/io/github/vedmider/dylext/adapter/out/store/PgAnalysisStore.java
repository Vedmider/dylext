package io.github.vedmider.dylext.adapter.out.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Postgres analysis/evidence store with TTL + ring retention; evidence rows are self-contained (§13). */
@Repository
public class PgAnalysisStore implements AnalysisStore {

    private static final TypeReference<List<OmittedEntry>> OMITTED = new TypeReference<>() { };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    public PgAnalysisStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void save(AnalysisResult r) {
        jdbc.update("""
                INSERT INTO analysis_results
                    (analysis_id, repo_id, repo_revision, workflow, token_budget, tokens_used,
                     omitted, limitations, expires_at, principal)
                VALUES (?,?,?,?,?,?,?::jsonb,?::jsonb,?,?)
                """,
                r.analysisId(), r.repoId(), r.repoRevision(), r.workflow(), r.tokenBudget(),
                r.tokensUsed(), writeOmitted(r.omitted()), writeLimitations(r.limitations()),
                Timestamp.from(r.expiresAt()), Principals.current());
        List<Object[]> rows = new java.util.ArrayList<>();
        int seq = 0;
        for (Evidence e : r.evidence()) {
            rows.add(new Object[]{r.analysisId(), e.evidenceId(), seq++, e.category().wire(), e.subjectUri(),
                    e.repoPath(), e.startLine(), e.endLine(), e.revision(), e.sourceProvider(),
                    e.freshness().wire(), e.content(), e.tokenCost(), e.includedInInitialResponse(),
                    e.certainty() == null ? null : e.certainty().wire(), e.distance()});
        }
        jdbc.batchUpdate("""
                INSERT INTO evidence_items
                    (analysis_id, evidence_id, seq, category, subject_uri, repo_path, start_line,
                     end_line, revision, source_provider, freshness, content, token_cost, included_initial, certainty,
                     distance)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, rows);
    }

    @Override
    public void materialize(String analysisId, List<Evidence> rows) {
        jdbc.batchUpdate("UPDATE evidence_items SET content = ?, token_cost = ?, freshness = ? "
                        + "WHERE analysis_id = ? AND evidence_id = ? AND content = ''",
                rows.stream().map(e -> new Object[]{e.content(), e.tokenCost(), e.freshness().wire(), analysisId,
                        e.evidenceId()}).toList());
    }

    @Override
    public Optional<AnalysisResult> find(String analysisId, Instant now) {
        List<AnalysisResult> rows = jdbc.query("""
                SELECT * FROM analysis_results WHERE analysis_id=? AND expires_at > ? AND principal = ?
                """, RESULT, analysisId, Timestamp.from(now), Principals.current());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        AnalysisResult meta = rows.get(0);
        List<Evidence> evidence = jdbc.query(
                "SELECT * FROM evidence_items WHERE analysis_id=? ORDER BY seq", EVIDENCE, analysisId);
        return Optional.of(withEvidence(meta, evidence));
    }

    @Override
    public List<Evidence> findEvidence(String analysisId, List<String> evidenceIds, Instant now) {
        if (evidenceIds.isEmpty() || find(analysisId, now).isEmpty()) {
            return List.of();
        }
        List<Evidence> all = jdbc.query(
                "SELECT * FROM evidence_items WHERE analysis_id=?", EVIDENCE, analysisId);
        List<Evidence> out = new ArrayList<>();
        for (String id : evidenceIds) {
            all.stream().filter(e -> e.evidenceId().equals(id)).findFirst().ifPresent(out::add);
        }
        return out;
    }

    @Override
    public int sweepExpired(Instant now) {
        return jdbc.update("DELETE FROM analysis_results WHERE expires_at <= ?", Timestamp.from(now));
    }

    @Override
    public int enforceRing(int maxAnalyses) {
        return jdbc.update("""
                DELETE FROM analysis_results
                WHERE analysis_id NOT IN (
                    SELECT analysis_id FROM analysis_results ORDER BY seq DESC LIMIT ?
                )
                """, Math.max(maxAnalyses, 0));
    }

    private static AnalysisResult withEvidence(AnalysisResult meta, List<Evidence> evidence) {
        return new AnalysisResult(meta.analysisId(), meta.repoId(), meta.repoRevision(), meta.workflow(),
                meta.tokenBudget(), meta.tokensUsed(), meta.omitted(), meta.limitations(),
                meta.expiresAt(), evidence);
    }

    private final RowMapper<AnalysisResult> RESULT = (rs, i) -> new AnalysisResult(
            rs.getString("analysis_id"), rs.getString("repo_id"), rs.getString("repo_revision"),
            rs.getString("workflow"), rs.getInt("token_budget"), rs.getInt("tokens_used"),
            readOmitted(rs.getString("omitted")), readLimitations(rs.getString("limitations")),
            rs.getTimestamp("expires_at").toInstant(), List.of());

    private final RowMapper<Evidence> EVIDENCE = (rs, i) -> new Evidence(
            rs.getString("evidence_id"), EvidenceCategory.fromWire(rs.getString("category")),
            rs.getString("subject_uri"), rs.getString("repo_path"), rs.getInt("start_line"),
            rs.getInt("end_line"), rs.getString("revision"), rs.getString("source_provider"),
            Freshness.fromWire(rs.getString("freshness")), rs.getString("content"),
            rs.getInt("token_cost"), rs.getBoolean("included_initial"),
            rs.getString("certainty") == null ? null : ImpactCertainty.fromWire(rs.getString("certainty")),
            rs.getInt("distance"));

    private String writeOmitted(List<OmittedEntry> v) {
        return write(v);
    }

    private String writeLimitations(List<Limitation> v) {
        return write(v.stream().map(Limitation::wire).toList());
    }

    private String write(Object v) {
        try {
            return json.writeValueAsString(v);
        } catch (Exception e) {
            throw new IllegalStateException("serializing analysis json", e);
        }
    }

    private List<OmittedEntry> readOmitted(String text) {
        try {
            return text == null ? List.of() : json.readValue(text, OMITTED);
        } catch (Exception e) {
            throw new IllegalStateException("reading omitted json", e);
        }
    }

    private List<Limitation> readLimitations(String text) {
        try {
            if (text == null) {
                return List.of();
            }
            List<String> wires = json.readValue(text, new TypeReference<List<String>>() { });
            return wires.stream().map(Limitation::fromWire).toList();
        } catch (Exception e) {
            throw new IllegalStateException("reading limitations json", e);
        }
    }
}
