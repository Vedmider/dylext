package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;

import io.github.vedmider.dylext.application.HarnessService.Report;
import io.github.vedmider.dylext.application.HarnessService.Task;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class HarnessServiceIT extends SharedPostgresTestBase {


    @Autowired
    private IndexUseCase index;

    @Autowired
    private HarnessService harness;

    private static final List<Task> TASKS = List.of(
            new Task("find retrieval service", "searchSymbols", 5, true),
            new Task("locate token ledger", "recordServed", 5, true),
            new Task("git working changes", "workingChanges", 5, false));

    @Test
    void producesPopulatedSavingsTableOverRealTasks() {
        String repo = "self";
        index.index(repo, java.nio.file.Path.of("src/main/java").toAbsolutePath().toString());

        Report report = harness.run(repo, TASKS);

        assertThat(report.rows()).hasSize(3);
        assertThat(report.rows()).allSatisfy(r -> {
            assertThat(r.withMcpTokens()).isPositive();
            assertThat(r.hits()).isPositive();
        });
        assertThat(report.totalWithout()).isPositive();
        assertThat(report.toMarkdown()).contains("WITH-MCP", "total");
    }

    @Test
    void withMcpCostsFewerTokensThanReadingWholeFilesInAggregate() {
        String repo = "self2";
        index.index(repo, java.nio.file.Path.of("src/main/java").toAbsolutePath().toString());

        Report report = harness.run(repo, TASKS);

        assertThat(report.totalWithMcp()).isLessThan(report.totalWithout());
        assertThat(report.totalSavedPercent()).isGreaterThan(0.0);
    }
}
