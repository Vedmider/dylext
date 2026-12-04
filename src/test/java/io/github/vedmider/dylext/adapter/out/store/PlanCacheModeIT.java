package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** F-074: after 5 executions Postgres switched the snapshot `incoming` query to a generic nested-loop plan (~15x slower). */
@SpringBootTest
class PlanCacheModeIT extends SharedPostgresTestBase {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void pooledPostgresConnectionsAlwaysPlanWithTheActualParameters() {
        assumeFalse(SQLITE, "plan_cache_mode is a Postgres setting");
        for (int i = 0; i < 8; i++) {
            assertThat(jdbc.queryForObject("SHOW plan_cache_mode", String.class))
                    .as("connection %d", i).isEqualTo("force_custom_plan");
        }
    }
}
