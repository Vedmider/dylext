package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.15-review-via-interface.md (UC-G15.1, UC-G15.2). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ReviewViaInterfaceFromSpecIT extends SharedPostgresTestBase {

    private static final String PG = "package p;\npublic class PgStore implements Store {\n"
            + "    public void put(String k) {\n        int a = 1;\n    }\n}\n";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ReviewChangeUseCase review;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Files.createDirectories(dir.resolve(path).getParent());
        Files.writeString(dir.resolve(path), text);
    }

    private void init(String repo) throws Exception {
        Git.init().setDirectory(dir.toFile()).call().close();
        write("p/Store.java", "package p;\npublic interface Store {\n    void put(String k);\n}\n");
        write("p/PgStore.java", PG);
        write("p/Holder.java", "package p;\npublic class Holder {\n    private Store store;\n}\n");
        try (Git git = Git.open(dir.toFile())) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync(repo, dir.toString());
    }

    private List<Finding> viaInterface(String repo) {
        ReviewChangePayload p = (ReviewChangePayload) review.review(repo, null, null, List.of(), List.of(), 0).payload();
        return p.findings().stream().filter(f -> f.message().contains("(via_interface)")).toList();
    }

    @Test
    void signatureChangeListsInterfaceUsersAsPotential() throws Exception {
        init("rvi1");
        write("p/PgStore.java", PG.replace("put(String k)", "put(String k, int v)"));

        List<Finding> fs = viaInterface("rvi1");

        assertThat(fs).hasSize(1);
        assertThat(fs.get(0).confidence()).isEqualTo(0.4);
        assertThat(fs.get(0).severity()).isEqualTo("medium");
        assertThat(fs.get(0).message()).contains("Store").contains("put");
    }

    @Test
    void bodyChangeListsNoInterfaceUsers() throws Exception {
        init("rvi2");
        write("p/PgStore.java", PG.replace("int a = 1;", "int a = 2;"));

        assertThat(viaInterface("rvi2")).isEmpty();
    }
}
