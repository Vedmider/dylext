package io.github.vedmider.dylext.adapter.out.store.sqlite;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Authored from specs/S3.3-sqlite-recovery.md (guard). */
class SqliteGuardFromSpecTest {

    @TempDir
    Path dir;

    private static void sql(Path db, String... statements) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement st = c.createStatement()) {
            for (String s : statements) {
                st.execute(s);
            }
        }
    }

    private long corruptCopies() throws Exception {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().startsWith("d.db.corrupt-")).count();
        }
    }

    @Test
    void aMissingFileIsNew() {
        assertThat(SqliteGuard.check(dir.resolve("d.db"), 1).status()).isEqualTo(SqliteGuard.Status.NEW);
    }

    @Test
    void aFileThatIsNotADatabaseIsQuarantined() throws Exception {
        Path db = dir.resolve("d.db");
        Files.writeString(db, "this is not sqlite ".repeat(200));
        SqliteGuard.Outcome o = SqliteGuard.check(db, 1);
        assertThat(o.status()).isEqualTo(SqliteGuard.Status.QUARANTINED);
        assertThat(Files.exists(db)).isFalse();
        assertThat(corruptCopies()).isEqualTo(1);
    }

    @Test
    void aSchemaNewerThanThisBuildIsQuarantinedAndItsReposAreRecovered() throws Exception {
        Path db = dir.resolve("d.db");
        sql(db, "CREATE TABLE flyway_schema_history (installed_rank INT, version TEXT, success BOOLEAN)",
                "INSERT INTO flyway_schema_history VALUES (1, '1', 1), (2, '99', 1)",
                "CREATE TABLE repo_state (repo TEXT, root TEXT)", "INSERT INTO repo_state VALUES ('r', '/x/r')");
        SqliteGuard.Outcome o = SqliteGuard.check(db, 1);
        assertThat(o.status()).isEqualTo(SqliteGuard.Status.QUARANTINED);
        assertThat(o.reason()).contains("newer");
        assertThat(o.repos()).containsEntry("r", "/x/r");
    }

    @Test
    void aHealthyDatabaseIsLeftUntouched() throws Exception {
        Path db = dir.resolve("d.db");
        sql(db, "CREATE TABLE flyway_schema_history (installed_rank INT, version TEXT, success BOOLEAN)",
                "INSERT INTO flyway_schema_history VALUES (1, '1', 1)");
        assertThat(SqliteGuard.check(db, 1).status()).isEqualTo(SqliteGuard.Status.OK);
        assertThat(Files.exists(db)).isTrue();
        assertThat(corruptCopies()).isZero();
    }

    @Test
    void aFailedMigrationRowIsQuarantined() throws Exception {
        Path db = dir.resolve("d.db");
        sql(db, "CREATE TABLE flyway_schema_history (installed_rank INT, version TEXT, success BOOLEAN)",
                "INSERT INTO flyway_schema_history VALUES (1, '1', 0)");
        assertThat(SqliteGuard.check(db, 1).status()).isEqualTo(SqliteGuard.Status.QUARANTINED);
    }

    @Test
    void theRegistryFileIsTheFallbackWhenTheDatabaseCannotBeRead() throws Exception {
        Path db = dir.resolve("d.db");
        Files.writeString(db, "garbage".repeat(100));
        Files.writeString(dir.resolve("d.db.repos"), "a\t/src/a\nb\t/src/b\n");
        assertThat(SqliteGuard.check(db, 1).repos()).containsEntry("a", "/src/a").containsEntry("b", "/src/b");
    }
}
