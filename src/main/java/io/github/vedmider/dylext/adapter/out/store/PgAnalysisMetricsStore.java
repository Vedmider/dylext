package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
import io.github.vedmider.dylext.domain.analysis.AnalysisMetricsSummary;
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Postgres KPI store: one row per analysis, follow-ups counted in place, aggregates computed in SQL. */
@Repository
public class PgAnalysisMetricsStore implements AnalysisMetricsStore {

    private final JdbcTemplate jdbc;

    public PgAnalysisMetricsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(AnalysisMetric m) {
        jdbc.update("""
                INSERT INTO analysis_metrics (analysis_id, workflow, tokens_used, content_tokens, overhead,
                                              rows_included, rows_omitted)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT (analysis_id) DO NOTHING
                """, m.analysisId(), m.workflow(), m.tokensUsed(), m.contentTokens(), m.overheadRatio(),
                m.rowsIncluded(), m.rowsOmitted());
    }

    @Override
    public void followup(String analysisId) {
        jdbc.update("UPDATE analysis_metrics SET followups = followups + 1 WHERE analysis_id = ?", analysisId);
    }

    @Override
    public AnalysisMetricsSummary summary() {
        Map<String, Long> byWorkflow = new LinkedHashMap<>();
        jdbc.query("SELECT workflow, count(*) FROM analysis_metrics GROUP BY workflow ORDER BY workflow",
                rs -> { byWorkflow.put(rs.getString(1), rs.getLong(2)); });
        if (StoreDialect.isSqlite(jdbc)) {
            return summaryComputedInJava(byWorkflow);
        }
        return jdbc.queryForObject("""
                SELECT count(*) AS n, count(*) FILTER (WHERE followups > 0) AS f,
                       COALESCE(percentile_cont(0.5) WITHIN GROUP (ORDER BY overhead), 0) AS med,
                       COALESCE(percentile_cont(0.95) WITHIN GROUP (ORDER BY overhead), 0) AS p95
                FROM analysis_metrics
                """, (rs, i) -> {
            long n = rs.getLong("n");
            long f = rs.getLong("f");
            return new AnalysisMetricsSummary(n, f, n == 0 ? 1.0 : (n - f) / (double) n,
                    rs.getDouble("med"), rs.getDouble("p95"), byWorkflow);
        });
    }

    /** SQLite has no percentile_cont: same continuous percentiles over the sorted overheads. */
    private AnalysisMetricsSummary summaryComputedInJava(Map<String, Long> byWorkflow) {
        java.util.List<Double> overheads = jdbc.queryForList("SELECT overhead FROM analysis_metrics ORDER BY overhead",
                Double.class);
        Long followed = jdbc.queryForObject("SELECT count(*) FROM analysis_metrics WHERE followups > 0", Long.class);
        long n = overheads.size();
        long f = followed == null ? 0 : followed;
        return new AnalysisMetricsSummary(n, f, n == 0 ? 1.0 : (n - f) / (double) n, percentile(overheads, 0.5),
                percentile(overheads, 0.95), byWorkflow);
    }

    static double percentile(java.util.List<Double> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0;
        }
        double pos = p * (sorted.size() - 1);
        int lo = (int) Math.floor(pos);
        int hi = (int) Math.ceil(pos);
        return sorted.get(lo) + (sorted.get(hi) - sorted.get(lo)) * (pos - lo);
    }
}
