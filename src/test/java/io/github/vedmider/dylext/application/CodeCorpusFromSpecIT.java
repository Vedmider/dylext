package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.adapter.in.mcp.McpDispatcher;
import io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase;
import io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase.Check;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S4.11-grounded-code-recall.md: the Dylext corpus and verification side. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class CodeCorpusFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private CodeCorpusUseCase corpus;
    @Autowired
    private McpDispatcher mcp;

    @TempDir
    Path dir;

    @Test
    void typedSymbolsArePagedWithSplitWordsAndRecalledIdsAreVerified() throws Exception {
        Files.writeString(dir.resolve("CertRotator.java"), """
                /** Rotates TLS certificates before expiry. */
                public class CertRotator {
                    private int days;
                    /** Renews the certificate. */
                    public void rotateCertificates(String alias) {
                    }
                }
                """);
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync("cc1", dir.toString());
        }

        CodeCorpusUseCase.Page all = corpus.corpus("cc1", 0, 0);
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.revision()).hasSize(40);
        assertThat(all.items()).extracting(CodeCorpusUseCase.Item::symbolId)
                .containsExactly("cc1:CertRotator.java:CertRotator", "cc1:CertRotator.java:CertRotator#rotateCertificates(String)");
        String method = all.items().get(1).text();
        assertThat(method).startsWith("method CertRotator#rotateCertificates(String)").contains("Renews the certificate")
                .contains("words: cert rotator rotate certificates");
        assertThat(corpus.corpus("cc1", 1, 1).items()).hasSize(1);

        List<Check> checks = corpus.verify(List.of("cc1:CertRotator.java:CertRotator", "cc1:Gone.java:Gone#x()"))
                .symbols();
        assertThat(checks).extracting(Check::exists).containsExactly(true, false);
        assertThat(checks.get(0).kind()).isEqualTo("CLASS");
        assertThat(checks.get(0).path()).isEqualTo("CertRotator.java");

        assertThat(mcp.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .contains("\"code_corpus\"").contains("\"verify_symbols\"");
        assertThat(mcp.handle("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":"
                + "\"verify_symbols\",\"arguments\":{\"ids\":[\"cc1:Gone.java:Gone#x()\"]}}}")).contains("\"exists\":false");
    }
}
