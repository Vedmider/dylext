package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.PrepareContextPayload;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.5-prepare-single-ledger-row.md (UC-G5.3). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class PrepareFreshnessFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private PrepareContextUseCase prepare;

    @TempDir
    Path dir;

    @Test
    void targetSearchSeesANewCommit() throws Exception {
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync("pf1", dir.toString());
            Files.writeString(dir.resolve("A.java"), "public class A { void a() {} void zorblaxify() {} }\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("two").setAuthor("T", "t@e.com").setSign(false).call();
        }

        PrepareContextPayload p = (PrepareContextPayload) prepare.prepare("pf1", "zorblaxify", 3, 0, Verbosity.COMPACT)
                .payload();

        assertThat(p.targets()).extracting(SymbolDigest::name).contains("zorblaxify");
    }
}
