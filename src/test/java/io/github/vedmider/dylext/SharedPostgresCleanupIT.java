package io.github.vedmider.dylext;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class SharedPostgresCleanupIT extends SharedPostgresTestBase {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void theClassCleanupEmptiesEveryTableButKeepsTheMigratedSchema() throws Exception {
        jdbc.update("INSERT INTO repo_state (repo, root) VALUES ('cleanup-probe', '/tmp/cleanup-probe')");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repo_state", Integer.class)).isPositive();

        new CleanDatabaseAfterClass().afterAll(null);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM repo_state", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class)).isPositive();
    }
}
