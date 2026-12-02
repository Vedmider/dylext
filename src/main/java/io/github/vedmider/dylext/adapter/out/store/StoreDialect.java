package io.github.vedmider.dylext.adapter.out.store;

import org.springframework.jdbc.core.JdbcTemplate;

/** Which SQL dialect a store's template talks to; Postgres unless the DataSource is the SQLite wrapper (S3.2). */
final class StoreDialect {

    private StoreDialect() {}

    static boolean isSqlite(JdbcTemplate jdbc) {
        try {
            return jdbc.getDataSource() != null && jdbc.getDataSource()
                    .isWrapperFor(io.github.vedmider.dylext.adapter.out.store.sqlite.SqliteDataSource.class);
        } catch (java.sql.SQLException e) {
            return false;
        }
    }
}
