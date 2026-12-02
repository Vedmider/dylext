package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** F-044: a DB outage must not WARN on every 2 s poll; one WARN when it starts, one INFO when it ends. */
class DeferredReopenWorkerOutageLogTest {

    @Test
    void anOutageLogsOneWarningAndOneRecoveryLine() {
        DigestStore store = mock(DigestStore.class);
        when(store.reposWithPendingReopen())
                .thenThrow(new IllegalStateException("db down"))
                .thenThrow(new IllegalStateException("db down"))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn(List.of());
        DeferredReopenWorker worker = new DeferredReopenWorker(store, mock(ResponseCache.class), 10);
        Logger log = (Logger) LoggerFactory.getLogger(DeferredReopenWorker.class);
        ListAppender<ILoggingEvent> app = new ListAppender<>();
        app.start();
        log.addAppender(app);
        try {
            for (int i = 0; i < 5; i++) {
                worker.scheduled();
            }
        } finally {
            log.detachAppender(app);
        }
        assertThat(app.list.stream().filter(e -> e.getLevel() == Level.WARN)).hasSize(1);
        assertThat(app.list.stream().filter(e -> e.getLevel() == Level.INFO)).hasSize(1);
    }
}
