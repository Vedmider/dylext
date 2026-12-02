package io.github.vedmider.dylext;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListener;
import org.springframework.test.context.TestExecutionListeners;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One pgvector container for the whole IT run (Testcontainers singleton pattern; Ryuk removes it even if the JVM is
 * killed). Every test method is DB-atomic: it starts on an empty database, populates what it needs, and afterwards its
 * context is closed and every table is emptied, so test order never matters (F-045).
 */
@TestExecutionListeners(listeners = SharedPostgresTestBase.DatabaseIsolation.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
public abstract class SharedPostgresTestBase {

    @ServiceConnection
    protected static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withLabel("io.github.vedmider.dylext.it", "shared-postgres");

    static {
        postgres.start();
    }

    /** Application tables (everything but Flyway's history) that still hold rows. */
    public static List<String> nonEmptyTables() throws SQLException {
        List<String> dirty = new ArrayList<>();
        try (Connection c = connect(); Statement st = c.createStatement()) {
            for (String t : tables(st)) {
                try (ResultSet rs = st.executeQuery("SELECT EXISTS (SELECT 1 FROM " + t + ")")) {
                    if (rs.next() && rs.getBoolean(1)) {
                        dirty.add(t);
                    }
                }
            }
        }
        return dirty;
    }

    public static void truncateAll() throws SQLException {
        try (Connection c = connect(); Statement st = c.createStatement()) {
            List<String> tables = tables(st);
            if (!tables.isEmpty()) {
                st.execute("TRUNCATE " + String.join(", ", tables) + " RESTART IDENTITY CASCADE");
            }
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static List<String> tables(Statement st) throws SQLException {
        List<String> out = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("SELECT quote_ident(tablename) FROM pg_tables "
                + "WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'")) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    /** Before: the DB must be empty (a leak fails loudly). After: close the context first, then empty the DB. */
    static final class DatabaseIsolation implements TestExecutionListener, org.springframework.core.Ordered {
        // Highest precedence: before-callbacks run first and after-callbacks run last, after every other listener.
        @Override
        public int getOrder() {
            return org.springframework.core.Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public void beforeTestMethod(TestContext ctx) throws Exception {
            List<String> dirty = nonEmptyTables();
            if (!dirty.isEmpty()) {
                truncateAll();
                throw new IllegalStateException("test started on a non-empty database (leak from an earlier test): "
                        + dirty);
            }
        }

        @Override
        public void afterTestMethod(TestContext ctx) throws Exception {
            ctx.markApplicationContextDirty(DirtiesContext.HierarchyMode.EXHAUSTIVE);
            if (ctx.hasApplicationContext()) {
                throw new IllegalStateException("context still open after markApplicationContextDirty; "
                        + "its background tasks could write after the cleanup");
            }
            truncateAll();
        }
    }
}
