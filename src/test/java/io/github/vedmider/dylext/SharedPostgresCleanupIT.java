package io.github.vedmider.dylext;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@TestMethodOrder(MethodOrderer.Random.class)
class SharedPostgresCleanupIT extends SharedPostgresTestBase {

    @Autowired
    private JdbcTemplate jdbc;

    @RepeatedTest(3)
    void everyTestStartsOnAnEmptyDatabaseWhateverRanBefore() throws Exception {
        assertThat(nonEmptyTables()).as("rows left by an earlier test").isEmpty();
        jdbc.update("INSERT INTO repo_state (repo, root) VALUES ('isolation-probe', '/tmp/isolation-probe')");
    }

    @Test
    void truncateEmptiesEveryTableButKeepsTheMigratedSchema() throws Exception {
        jdbc.update("INSERT INTO repo_state (repo, root) VALUES ('cleanup-probe', '/tmp/cleanup-probe')");

        truncateAll();

        assertThat(nonEmptyTables()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class)).isPositive();
    }
}
