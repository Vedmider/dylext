package io.github.vedmider.dylext.adapter.out.store.sqlite;

import org.springframework.context.event.EventListener;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import io.github.vedmider.dylext.application.RepoIndexedEvent;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * A {@code jdbc:sqlite:} datasource (profile {@code sqlite}, specs/S3.2/S3.3): the file is checked and quarantined
 * before it is opened, the pooled DataSource is wrapped by {@link SqliteDataSource}, and quarantined repos are rebuilt.
 */
@Configuration
@ConditionalOnExpression("'${spring.datasource.url:}'.startsWith('jdbc:sqlite:')")
public class SqliteConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(SqliteConfiguration.class);
    private static final Pattern VERSION = Pattern.compile("V(\\d+)__.*\\.sql");

    /** What the pre-open check found; one per context. */
    public static final class Recovery {
        private volatile SqliteGuard.Outcome outcome = new SqliteGuard.Outcome(SqliteGuard.Status.NEW, null, null, Map.of());
        private volatile Path db;

        public SqliteGuard.Outcome outcome() {
            return outcome;
        }
    }

    @Bean
    static Recovery sqliteRecovery() {
        return new Recovery();
    }

    @Bean
    static BeanFactoryPostProcessor sqliteGuard(Environment env) {
        return factory -> {
            Path db = fileOf(env.getProperty("spring.datasource.url", ""));
            if (db == null) {
                return;
            }
            createParentDirectory(db);
            Recovery r = factory.getBean(Recovery.class);
            r.db = db;
            long retentionDays = Long.parseLong(env.getProperty("dylext.sqlite.corrupt-retention-days", "7"));
            int removed = SqliteGuard.removeOldQuarantines(db, retentionDays * 24 * 3600 * 1000, System.currentTimeMillis());
            if (removed > 0) {
                LOG.info("removed {} quarantined SQLite file(s) older than {} days", removed, retentionDays);
            }
            r.outcome = SqliteGuard.check(db, knownSchemaVersion());
            if (r.outcome.status() == SqliteGuard.Status.QUARANTINED) {
                LOG.warn("SQLite index {} quarantined to {} ({}); rebuilding {} repo(s) from Git: {}", db,
                        r.outcome.quarantined(), r.outcome.reason(), r.outcome.repos().size(), r.outcome.repos().keySet());
            }
        };
    }

    @Bean
    static BeanPostProcessor sqliteDataSourceWrapper() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                return bean instanceof DataSource ds && !(bean instanceof SqliteDataSource) ? new SqliteDataSource(ds) : bean;
            }
        };
    }

    @Bean
    ApplicationRunner sqliteRebuild(Recovery recovery, IndexUseCase index) {
        return args -> {
            if (recovery.outcome().status() != SqliteGuard.Status.QUARANTINED) {
                return;
            }
            Map<String, String> repos = recovery.outcome().repos();
            int threads = Math.max(1, Math.min(repos.size(), Math.min(4, Runtime.getRuntime().availableProcessors())));
            ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "dylext-sqlite-rebuild");
                t.setDaemon(true);
                return t;
            });
            repos.forEach((repo, root) -> pool.submit(() -> {
                if (!Files.isDirectory(Path.of(root, ".git")) && !Files.isRegularFile(Path.of(root, ".git"))) {
                    LOG.warn("not rebuilding {}: {} is no longer a Git work tree", repo, root);
                    return;
                }
                try {
                    index.index(repo, root);
                    LOG.info("rebuilt {} from {}", repo, root);
                } catch (RuntimeException e) {
                    LOG.warn("rebuild of {} failed: {}", repo, e.toString());
                }
            }));
            pool.shutdown();   // S5.30: repos rebuild in parallel; the threads end when the queue is empty
        };
    }

    @Bean
    RegistryWriter sqliteRegistryWriter(Recovery recovery, JdbcTemplate jdbc) {
        return new RegistryWriter(recovery, jdbc);
    }

    /** Keeps {@code <db>.repos} current so a later quarantine can rebuild even an unreadable file's repos. */
    public static final class RegistryWriter {
        private final Recovery recovery;
        private final JdbcTemplate jdbc;

        RegistryWriter(Recovery recovery, JdbcTemplate jdbc) {
            this.recovery = recovery;
            this.jdbc = jdbc;
        }

        /** S5.30: a newly indexed repo is registered at once, not at the next scheduled refresh. */
        @EventListener
        public void onRepoIndexed(RepoIndexedEvent event) {
            write();
        }

        @Scheduled(initialDelay = 0, fixedDelay = 60_000)
        public synchronized void write() {
            if (recovery.db == null) {
                return;
            }
            try {
                StringBuilder sb = new StringBuilder();
                jdbc.query("SELECT repo, root FROM repo_state ORDER BY repo",
                        rs -> { sb.append(rs.getString(1)).append('\t').append(rs.getString(2)).append('\n'); });
                Path registry = SqliteGuard.registryOf(recovery.db);
                Path tmp = registry.resolveSibling(registry.getFileName() + ".tmp");
                Files.writeString(tmp, sb.toString());
                Files.move(tmp, registry, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException e) {
                LOG.debug("repo registry not written: {}", e.toString());
            }
        }
    }

    static Path fileOf(String url) {
        if (!url.startsWith("jdbc:sqlite:")) {
            return null;
        }
        String rest = url.substring("jdbc:sqlite:".length());
        int q = rest.indexOf('?');
        String file = q >= 0 ? rest.substring(0, q) : rest;
        return file.isBlank() || file.startsWith(":memory:") ? null : Path.of(file).toAbsolutePath();
    }

    static int knownSchemaVersion() {
        try {
            int max = 0;
            for (var r : new PathMatchingResourcePatternResolver().getResources("classpath:db/migration-sqlite/V*__*.sql")) {
                Matcher m = VERSION.matcher(String.valueOf(r.getFilename()));
                if (m.matches()) {
                    max = Math.max(max, Integer.parseInt(m.group(1)));
                }
            }
            return max;
        } catch (IOException e) {
            throw new IllegalStateException("cannot list the SQLite migrations", e);
        }
    }

    private static void createParentDirectory(Path db) {
        try {
            if (db.getParent() != null) {
                Files.createDirectories(db.getParent());
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot create the SQLite directory " + db.getParent(), e);
        }
    }
}
