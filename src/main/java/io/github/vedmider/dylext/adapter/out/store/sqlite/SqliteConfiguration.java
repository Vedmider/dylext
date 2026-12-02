package io.github.vedmider.dylext.adapter.out.store.sqlite;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.env.Environment;

/** A {@code jdbc:sqlite:} datasource (profile {@code sqlite}, specs/S3.2) gets wrapped by {@link SqliteDataSource}. */
@Configuration
@ConditionalOnExpression("'${spring.datasource.url:}'.startsWith('jdbc:sqlite:')")
public class SqliteConfiguration {

    @Bean
    static BeanPostProcessor sqliteDataSourceWrapper(Environment env) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof DataSource ds && !(bean instanceof SqliteDataSource)) {
                    createParentDirectory(env.getProperty("dylext.sqlite.path"));
                    return new SqliteDataSource(ds);
                }
                return bean;
            }
        };
    }

    private static void createParentDirectory(String path) {
        if (path == null || path.isBlank()) {
            return;
        }
        Path parent = Path.of(path).toAbsolutePath().getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot create the SQLite directory " + parent, e);
        }
    }
}
