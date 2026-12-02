package io.github.vedmider.dylext;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Authored from specs/S3.1-storage-ports.md. */
class StoragePortsFromSpecTest {

    private static final Path MAIN = Path.of("src/main/java/io/github/vedmider/dylext");
    private static final Pattern FORBIDDEN = Pattern.compile(
            "^import (java\\.sql\\.|javax\\.sql\\.|org\\.springframework\\.jdbc\\.|io\\.github\\.vedmider\\.dylext\\.adapter\\.out\\.store\\.)",
            Pattern.MULTILINE);

    private static List<Path> javaFiles(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    @Test
    void domainAndApplicationNeverTouchTheDatabaseDirectly() throws IOException {
        for (Path dir : List.of(MAIN.resolve("domain"), MAIN.resolve("application"))) {
            for (Path f : javaFiles(dir)) {
                String src = Files.readString(f);
                assertThat(FORBIDDEN.matcher(src).find()).as(f + " imports storage internals").isFalse();
                assertThat(src).as(f + " uses JDBC by qualified name").doesNotContain("org.springframework.jdbc.")
                        .doesNotContain("java.sql.");
            }
        }
    }

    @Test
    void everyStoreAdapterImplementsAPort() throws IOException {
        List<Path> stores;
        try (Stream<Path> l = Files.list(MAIN.resolve("adapter/out/store"))) {
            stores = l.filter(p -> p.toString().endsWith(".java")).toList();   // sqlite/ holds dialect infra, not stores
        }
        for (Path f : stores) {
            String src = Files.readString(f);
            if (src.contains("public class ") && !src.contains("abstract class ")) {
                assertThat(src).as(f + " must implement a domain port")
                        .containsPattern("implements [\\w.]*(Store|KnownRepos)\\b");
            }
        }
    }
}
