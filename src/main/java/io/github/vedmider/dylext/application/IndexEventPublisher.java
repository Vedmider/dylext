package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.UuidV7;
import io.github.vedmider.dylext.domain.model.ChangeSet;
import io.github.vedmider.dylext.domain.model.IndexEvent;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexEventsUseCase;
import io.github.vedmider.dylext.domain.port.out.OutboxStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Appends a `repo.index.updated` event when a clean snapshot at a new revision becomes READY (S4.8). */
@Service
public class IndexEventPublisher implements SnapshotReadyListener, IndexEventsUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(IndexEventPublisher.class);
    static final int LIST_CAP = 500;
    private static final int MAX_PAGE = 500;

    private final OutboxStore outbox;
    private final ChangeSetUseCase changeSets;
    private final int keep;

    public IndexEventPublisher(OutboxStore outbox, ChangeSetUseCase changeSets,
                               @Value("${dylext.outbox.keep:10000}") int keep) {
        this.outbox = outbox;
        this.changeSets = changeSets;
        this.keep = keep;
    }

    @Override
    public void onReady(Snapshot s) {
        if (s.isDirty()) {
            return;
        }
        Optional<IndexEvent> prev = outbox.lastFor(s.repo());
        if (prev.isPresent() && prev.get().revision().equals(s.baseRevision())) {
            return;
        }
        List<IndexEvent.Rename> renamed = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        boolean truncated = false;
        if (prev.isPresent()) {
            try {
                ChangeSet cs = changeSets.buildRange(s.repo(), prev.get().revision(), s.baseRevision());
                for (ChangeSet.ChangedFile f : cs.changedFiles()) {
                    for (ChangeSet.SymbolChange c : f.symbols()) {
                        switch (c.symbolChange()) {
                            case "renamed", "moved" -> renamed.add(new IndexEvent.Rename(c.beforeId(), c.afterId()));
                            case "removed" -> removed.add(c.beforeId());
                            case "signature_changed", "body_changed" -> changed.add(c.afterId());
                            default -> { }
                        }
                    }
                }
            } catch (RuntimeException e) {
                LOG.warn("index event diff {}..{} failed for {}: {}", prev.get().revision(), s.baseRevision(),
                        s.repo(), e.toString());
                truncated = true;
            }
            truncated |= renamed.size() > LIST_CAP || removed.size() > LIST_CAP || changed.size() > LIST_CAP;
        }
        outbox.append(new IndexEvent(0, UuidV7.generate().toString(), IndexEvent.TYPE, s.repo(), s.snapshotId(),
                prev.map(IndexEvent::snapshotId).orElse(null), s.baseRevision(),
                prev.map(IndexEvent::revision).orElse(null), cap(renamed), cap(removed), cap(changed), truncated));
        outbox.prune(keep);
    }

    private static <T> List<T> cap(List<T> list) {
        return list.size() <= LIST_CAP ? list : list.subList(0, LIST_CAP);
    }

    @Override
    public Page after(long seq, int limit) {
        int n = limit <= 0 ? 100 : Math.min(limit, MAX_PAGE);
        List<IndexEvent> events = outbox.after(Math.max(seq, 0), n);
        return new Page(events, events.isEmpty() ? Math.max(seq, 0) : events.get(events.size() - 1).seq());
    }
}
