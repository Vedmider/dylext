package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsCacheStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.23-diagnostics-limits.md (UC-G23.4), not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class DiagnosticsCacheStoreFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private DiagnosticsCacheStore cache;

    @Test
    void aStoredResultIsFoundAndARerunOverwritesIt() {
        assertThat(cache.find("cs|h")).isEmpty();
        cache.save("cs|h", "{\"runs\":[]}");
        cache.save("cs|h", "{\"runs\":[1]}");

        assertThat(cache.find("cs|h")).contains("{\"runs\":[1]}");
    }
}
