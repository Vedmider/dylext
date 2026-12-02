package io.github.vedmider.dylext.adapter.out.store.sqlite;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Authored from specs/S3.2-sqlite-adapter.md (dialect rewrites). */
class SqliteDialectFromSpecTest {

    @Test
    void anyOfAnArrayParameterBecomesAJsonEachInList() {
        assertThat(SqliteDialect.translate("SELECT * FROM symbols WHERE id = ANY (?)"))
                .isEqualTo("SELECT * FROM symbols WHERE id IN (SELECT value FROM json_each(?))");
        assertThat(SqliteDialect.translate("WHERE e.dst_id = ANY(?) AND x.dst_id = ANY (?)"))
                .isEqualTo("WHERE e.dst_id IN (SELECT value FROM json_each(?)) AND x.dst_id IN (SELECT value FROM json_each(?))");
    }

    @Test
    void arrayArgumentsBecomeJsonTextAndOthersAreUntouched() {
        Object[] out = SqliteDialect.args(new Object[]{"a", new String[]{"x", "y\"z"}, 3});
        assertThat(out).containsExactly("a", "[\"x\",\"y\\\"z\"]", 3);
    }

    @Test
    void castsIlikeAndStringAggAreRewritten() {
        assertThat(SqliteDialect.translate("SELECT ?::jsonb, e.ambiguous::text, a ILIKE b, string_agg(x, ',')"))
                .isEqualTo("SELECT ?, e.ambiguous, a LIKE b, group_concat(x, ',')");
    }

    @Test
    void aMultiTableAnalyzeIsSplitIntoOneStatementPerTable() {
        assertThat(SqliteDialect.statements("ANALYZE snapshot_edge_files, snapshot_symbols"))
                .containsExactly("ANALYZE snapshot_edge_files", "ANALYZE snapshot_symbols");
        assertThat(SqliteDialect.statements("SELECT 1")).containsExactly("SELECT 1");
    }

    @Test
    void textOutsideTheRewrittenConstructsIsIdentical() {
        String sql = "INSERT INTO edges (repo, src_id) VALUES (?, ?) ON CONFLICT DO NOTHING";
        assertThat(SqliteDialect.translate(sql)).isEqualTo(sql);
    }

    @Test
    void leftEscapeStringsAndJsonbFunctionsAreRewritten() {
        assertThat(SqliteDialect.translate("AND left(file_path, length(?::text)) = ?::text"))
                .isEqualTo("AND substr(file_path, 1, length(?)) = ?");
        assertThat(SqliteDialect.translate("concat_ws(E'\\x1f', a, b), E'\\x1e'"))
                .isEqualTo("concat_ws(char(31), a, b), char(30)");
        assertThat(SqliteDialect.translate("jsonb_array_length(facts)")).isEqualTo("json_array_length(facts)");
    }

    @Test
    void substringFromAndTheRegexOperatorAreRewritten() {
        assertThat(SqliteDialect.translate("substring(t.symbol_path FROM length(e2.dst_recv) + 2) ~ '^[A-Z]'"))
                .isEqualTo("substr(t.symbol_path, length(e2.dst_recv) + 2) REGEXP '^[A-Z]'");
    }

    @Test
    void binaryCollationAndBoolOrAreRewritten() {
        assertThat(SqliteDialect.translate("ORDER BY src_id COLLATE \"C\", SELECT bool_or(ambiguous)"))
                .isEqualTo("ORDER BY src_id COLLATE BINARY, SELECT max(ambiguous)");
    }

    @Test
    void notEqualAllOfAnArrayBecomesNotIn() {
        assertThat(SqliteDialect.translate("WHERE repo_path <> ALL (?)"))
                .isEqualTo("WHERE repo_path NOT IN (SELECT value FROM json_each(?))");
    }
}
