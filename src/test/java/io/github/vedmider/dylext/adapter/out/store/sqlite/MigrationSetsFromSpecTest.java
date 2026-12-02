package io.github.vedmider.dylext.adapter.out.store.sqlite;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Authored from specs/S3.3-sqlite-recovery.md: Postgres V(26+n) and SQLite V(1+n) carry the same change. */
class MigrationSetsFromSpecTest {

    private static final Pattern NAME = Pattern.compile("V(\\d+)__(.+)\\.sql");

    private static List<String> after(String dir, int baseline) throws IOException {
        try (Stream<Path> s = Files.list(Path.of("src/main/resources", dir))) {
            return s.map(p -> NAME.matcher(p.getFileName().toString())).filter(Matcher::matches)
                    .filter(m -> Integer.parseInt(m.group(1)) > baseline)
                    .sorted(java.util.Comparator.comparingInt(m -> Integer.parseInt(m.group(1))))
                    .map(m -> m.group(2)).toList();
        }
    }

    @Test
    void everyMigrationAfterTheBaselinesExistsInBothSets() throws IOException {
        assertThat(after("db/migration-sqlite", 1)).isEqualTo(after("db/migration", 26));
    }
}
