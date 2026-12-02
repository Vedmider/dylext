package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;

import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.LedgerStore.Totals;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class LedgerCoverageIT extends SharedPostgresTestBase {


    @Autowired private IndexUseCase index;
    @Autowired private RetrieveUseCase retrieve;
    @Autowired private ImpactUseCase impact;
    @Autowired private LedgerUseCase ledger;

    private static final String GREETER = """
            package demo;
            public class Greeter {
                public String greet(String who) { return "hi " + who; }
            }
            """;
    private static final String CALLER = """
            package demo;
            public class Caller {
                public String run() { return new Greeter().greet("x"); }
            }
            """;

    @Test
    void searchOutlineImpactAllRecordAWholeFileBaseline(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Greeter.java"), GREETER);
        Files.writeString(dir.resolve("demo/Caller.java"), CALLER);
        String repo = "ledgercov";
        index.index(repo, dir.toString());

        Totals before = ledger.totals();
        retrieve.searchSymbols(repo, "greet", 5);
        retrieve.outline(repo, "demo/Greeter.java");
        impact.impactOf(repo + ":demo/Greeter.java:demo.Greeter#greet(String)");
        Totals after = ledger.totals();

        assertThat(after.calls() - before.calls()).isGreaterThanOrEqualTo(3);
        assertThat(after.baselineTokens() - before.baselineTokens()).isPositive();
        assertThat(after.byTool()).extracting(io.github.vedmider.dylext.domain.port.out.LedgerStore.ToolTotal::tool)
                .contains("search_symbols", "outline", "impact_of");
    }

    @Autowired private io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase analyze;
    @Autowired private io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase explain;
    @Autowired private io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase prepare;

    @Test
    void eachWorkflowCallRecordsExactlyOneLedgerRowAgainstTheShownRowsFiles(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Greeter.java"), GREETER);
        Files.writeString(dir.resolve("demo/Caller.java"), CALLER);
        String repo = "ledgerwf";
        try (org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
            throw new IllegalStateException(e);
        }
        index.index(repo, dir.toString());
        String greet = repo + ":demo/Greeter.java:demo.Greeter#greet(String)";

        Totals before = ledger.totals();
        analyze.analyze(greet, 20, 0, io.github.vedmider.dylext.domain.analysis.Verbosity.COMPACT);
        explain.explain(greet, 20, 0, io.github.vedmider.dylext.domain.analysis.Verbosity.COMPACT);
        Totals after = ledger.totals();

        assertThat(after.calls() - before.calls()).as("one row per workflow call, none per evidence row").isEqualTo(2);
        assertThat(after.baselineTokens() - before.baselineTokens()).isPositive();
        assertThat(after.byTool()).extracting(io.github.vedmider.dylext.domain.port.out.LedgerStore.ToolTotal::tool)
                .contains("analyze_impact", "explain_symbol").doesNotContain("get_digest");
    }

    @Test
    void prepareRecordsExactlyOneLedgerRow(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Greeter.java"), GREETER);
        Files.writeString(dir.resolve("demo/Caller.java"), CALLER);
        String repo = "ledgerprep";
        try (org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
            throw new IllegalStateException(e);
        }
        index.index(repo, dir.toString());

        Totals before = ledger.totals();
        prepare.prepare(repo, "greet", 2, 0, io.github.vedmider.dylext.domain.analysis.Verbosity.COMPACT);
        Totals after = ledger.totals();

        assertThat(after.calls() - before.calls()).as("one row for prepare, none for its target search").isEqualTo(1);
        assertThat(after.byTool()).extracting(io.github.vedmider.dylext.domain.port.out.LedgerStore.ToolTotal::tool)
                .contains("prepare_implementation_context");
    }
}
