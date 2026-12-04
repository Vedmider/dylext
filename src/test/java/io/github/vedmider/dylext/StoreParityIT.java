package io.github.vedmider.dylext;

import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase;
import io.github.vedmider.dylext.domain.analysis.ExplainSymbolPayload;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.CompactEvidence;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** specs/S3.2: the same real-code fixture indexed into Postgres and SQLite answers identically. */
class StoreParityIT {

    private static final Path SOURCES = Path.of("src/main/java/io/github/vedmider/dylext");

    @TempDir
    Path repoDir;
    @TempDir
    Path sqliteDir;

    private Path fixture() throws Exception {
        try (Stream<Path> s = Files.walk(SOURCES)) {
            for (Path f : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                Path to = repoDir.resolve("src").resolve(SOURCES.relativize(f));
                Files.createDirectories(to.getParent());
                Files.copy(f, to);
            }
        }
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("fixture").setAuthor("T", "t@e.com").setSign(false).call();
        }
        return repoDir;
    }

    private Map<String, Object> answers(ConfigurableApplicationContext ctx, Path root) {
        ctx.getBean(SyncUseCase.class).sync("par", root.toString());
        JdbcTemplate jdbc = ctx.getBean(JdbcTemplate.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("symbols", new TreeSet<>(jdbc.queryForList("SELECT id || '|' || kind || '|' || signature FROM symbols "
                + "WHERE repo = 'par'", String.class)));
        out.put("edges", new TreeSet<>(jdbc.queryForList("SELECT src_id || '>' || dst_name || '>' || kind || '>' || "
                + "COALESCE(dst_id, '-') || '>' || edge_type || '>' || COALESCE(resolution_status, '-') || '>' || "
                + "COALESCE(impact_certainty, '-') FROM edges WHERE repo = 'par'", String.class)));
        List<String> types = new TreeSet<>(jdbc.queryForList("SELECT id FROM symbols WHERE repo = 'par' AND kind IN "
                + "('CLASS', 'INTERFACE')", String.class)).stream().limit(40).toList();   // Java order: collations differ
        ImpactUseCase impact = ctx.getBean(ImpactUseCase.class);
        AnalyzeImpactUseCase analyze = ctx.getBean(AnalyzeImpactUseCase.class);
        ExplainSymbolUseCase explain = ctx.getBean(ExplainSymbolUseCase.class);
        RetrieveUseCase retrieve = ctx.getBean(RetrieveUseCase.class);
        for (String t : new TreeSet<>(types)) {
            ImpactUseCase.Impact im = impact.impactOf(t);
            out.put("impact " + t, List.of(new TreeSet<>(im.callers()), new TreeSet<>(im.tests()),
                    new TreeSet<>(im.viaInterface())));
            List<String> rows = new ArrayList<>();
            for (Object r : ((AnalyzeImpactPayload) analyze.analyze(t, 20, 0, Verbosity.COMPACT).payload()).evidence()) {
                CompactEvidence c = (CompactEvidence) r;
                rows.add(c.cat() + " " + c.sym() + " " + c.at());
            }
            out.put("analyze " + t, rows);
            List<String> explained = new ArrayList<>();
            ExplainSymbolPayload ex = (ExplainSymbolPayload) explain.explain(t, 20, 0, Verbosity.COMPACT).payload();
            explained.add(ex.callers() + "/" + ex.tests() + "/" + ex.callees());
            for (Object r : ex.evidence()) {
                CompactEvidence c = (CompactEvidence) r;
                explained.add(c.cat() + " " + c.sym() + " " + c.at());
            }
            out.put("explain " + t, explained);   // UC-G30.7: every workflow tool, row by row
            String file = t.split(":", 3)[1];
            out.put("outline " + file, retrieve.outline("par", file).stream()
                    .map(d -> d.id() + " " + d.startLine() + "-" + d.endLine()).toList());
            String name = t.substring(t.lastIndexOf('.') + 1);
            out.put("search " + name, new TreeSet<>(retrieve.searchSymbols("par", name, 10).stream()
                    .map(RetrieveUseCase.SymbolDigest::id).toList()));
        }
        out.put("overview", ctx.getBean(RepoCatalogUseCase.class).overview("par").toString());
        return out;
    }

    private static ConfigurableApplicationContext start(String... props) {
        List<String> args = new ArrayList<>(List.of("--dylext.snapshots.async=false", "--spring.main.web-application-type=none"));
        for (String p : props) {
            args.add("--" + p);   // command-line args outrank application.yml (builder properties would not)
        }
        return new SpringApplicationBuilder(ContextMcpApplication.class).run(args.toArray(String[]::new));
    }

    @Test
    void postgresAndSqliteGiveTheSameIndexGraphImpactAndRankedEvidence() throws Exception {
        Path root = fixture();
        Map<String, Object> pg;
        try (PostgreSQLContainer<?> c = new PostgreSQLContainer<>(
                DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))) {
            c.start();
            try (ConfigurableApplicationContext ctx = start("spring.datasource.url=" + c.getJdbcUrl(),
                    "spring.datasource.username=" + c.getUsername(), "spring.datasource.password=" + c.getPassword())) {
                pg = answers(ctx, root);
            }
        }
        Map<String, Object> lite;
        try (ConfigurableApplicationContext ctx = start("spring.profiles.active=sqlite",
                "dylext.sqlite.path=" + sqliteDir.resolve("p.db"))) {
            lite = answers(ctx, root);
        }
        assertThat(((TreeSet<?>) pg.get("symbols"))).as("fixture is real code").hasSizeGreaterThan(500);
        assertThat(lite.keySet()).isEqualTo(pg.keySet());
        for (String k : pg.keySet()) {
            assertThat(lite.get(k)).as(k).isEqualTo(pg.get(k));
        }
    }
}
