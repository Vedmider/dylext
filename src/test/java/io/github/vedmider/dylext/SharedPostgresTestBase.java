package io.github.vedmider.dylext;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListener;
import org.springframework.test.context.TestExecutionListeners;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Store under test: Postgres by default, SQLite with {@code -Ddylext.it.store=sqlite} (specs/S3.2).
 * One pgvector container for the whole IT run (Testcontainers singleton pattern; Ryuk removes it even if the JVM is
 * killed). Every test method is DB-atomic: it starts on an empty database, populates what it needs, and afterwards its
 * context is closed and every table is emptied, so test order never matters (F-045).
 */
@TestExecutionListeners(listeners = SharedPostgresTestBase.DatabaseIsolation.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
public abstract class SharedPostgresTestBase {

    public static final boolean SQLITE = "sqlite".equalsIgnoreCase(System.getProperty("dylext.it.store", ""));

    private static final class Pg {
        static final PostgreSQLContainer<?> CONTAINER = new PostgreSQLContainer<>(
                DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
                .withLabel("io.github.vedmider.dylext.it", "shared-postgres");

        static {
            CONTAINER.start();
        }
    }

    private static final String SQLITE_URL = SQLITE ? sqliteUrl() : null;

    private static String sqliteUrl() {
        try {
            java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("tester-sqlite-it");
            return "jdbc:sqlite:" + dir.resolve("it.db") + "?journal_mode=WAL&busy_timeout=5000&foreign_keys=true&transaction_mode=IMMEDIATE";
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void store(DynamicPropertyRegistry r) {
        if (SQLITE) {
            r.add("spring.datasource.url", () -> SQLITE_URL);
            r.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
            r.add("spring.datasource.username", () -> "");
            r.add("spring.datasource.password", () -> "");
            r.add("spring.datasource.hikari.connection-init-sql", () -> "PRAGMA foreign_keys = ON");   // mirrors application-sqlite.yml
            r.add("spring.flyway.locations", () -> "classpath:db/migration-sqlite");
        } else {
            r.add("spring.datasource.url", Pg.CONTAINER::getJdbcUrl);
            r.add("spring.datasource.username", Pg.CONTAINER::getUsername);
            r.add("spring.datasource.password", Pg.CONTAINER::getPassword);
        }
    }

    /** Application tables (everything but Flyway's history) that still hold rows. */
    public static List<String> nonEmptyTables() throws SQLException {
        List<String> dirty = new ArrayList<>();
        try (Connection c = connect(); Statement st = c.createStatement()) {
            for (String t : tables(st)) {
                if (t.equals("owner_lease")) {
                    continue;   // S5.30: the starting context takes the write lease before the test runs
                }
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
            if (tables.isEmpty()) {
                return;
            }
            if (SQLITE) {
                st.execute("PRAGMA foreign_keys = OFF");
                for (String t : tables) {
                    st.execute("DELETE FROM " + t);
                }
                st.execute("DELETE FROM sqlite_sequence");
                st.execute("PRAGMA foreign_keys = ON");
            } else {
                st.execute("TRUNCATE " + String.join(", ", tables) + " RESTART IDENTITY CASCADE");
            }
        }
    }

    private static Connection connect() throws SQLException {
        return SQLITE ? DriverManager.getConnection(SQLITE_URL)
                : DriverManager.getConnection(Pg.CONTAINER.getJdbcUrl(), Pg.CONTAINER.getUsername(),
                        Pg.CONTAINER.getPassword());
    }

    private static List<String> tables(Statement st) throws SQLException {
        List<String> out = new ArrayList<>();
        String sql = SQLITE ? "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' "
                + "AND name <> 'flyway_schema_history'"
                : "SELECT quote_ident(tablename) FROM pg_tables WHERE schemaname = 'public' "
                + "AND tablename <> 'flyway_schema_history'";
        try (ResultSet rs = st.executeQuery(sql)) {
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
