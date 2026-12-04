package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.port.out.IndexActivityStore;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Which repos are being (re)indexed right now, the commit being built, and which files callers want first (S2.11).
 * With a store, another instance's index is visible too (S5.37 UC-G37.2): rows carry a heartbeat and expire after
 * {@code ttl} so a crashed instance does not mark a repo as building forever.
 */
@Component
public class IndexActivity {

    private static final Logger LOG = LoggerFactory.getLogger(IndexActivity.class);

    private final ConcurrentMap<String, AtomicInteger> running = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> heads = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Queue<String>> priority = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, long[]> remoteCheckedAt = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Optional<IndexActivityStore.Active>> remote = new ConcurrentHashMap<>();
    private final IndexActivityStore store;
    private final String holder;
    private final long ttlMs;
    private final long cacheMs;
    private final LongSupplier clock;

    /** In-memory only: this process's indexes. */
    public IndexActivity() {
        this(null, "local", 0, 0, System::currentTimeMillis);
    }

    @Autowired
    public IndexActivity(IndexActivityStore store, @Value("${dylext.index.activity-ttl-ms:30000}") long ttlMs,
                         @Value("${dylext.index.activity-cache-ms:1000}") long cacheMs) {
        this(store, UUID.randomUUID().toString(), ttlMs, cacheMs, System::currentTimeMillis);
    }

    public IndexActivity(IndexActivityStore store, String holder, long ttlMs, long cacheMs, LongSupplier clock) {
        this.store = store;
        this.holder = holder;
        this.ttlMs = ttlMs;
        this.cacheMs = cacheMs;
        this.clock = clock;
    }

    public void begin(String repo) {
        begin(repo, null);
    }

    /** {@code head}: the commit being indexed, reported as the revision of partial answers (specs/S2.11). */
    public void begin(String repo, String head) {
        running.computeIfAbsent(repo, r -> new AtomicInteger()).incrementAndGet();
        if (head != null) {
            heads.put(repo, head);
        }
        shared(() -> store.begin(repo, holder, head, clock.getAsLong()));
    }

    public void end(String repo) {
        AtomicInteger left = running.computeIfPresent(repo, (r, n) -> n.decrementAndGet() <= 0 ? null : n);
        if (left == null) {
            heads.remove(repo);
            priority.remove(repo);
            shared(() -> store.end(repo, holder));
        }
    }

    @Scheduled(fixedDelayString = "${dylext.index.activity-heartbeat-ms:10000}")
    public void heartbeat() {
        if (!running.isEmpty()) {
            shared(() -> store.heartbeat(holder, running.keySet(), clock.getAsLong()));
        }
    }

    public Optional<String> buildingHead(String repo) {
        if (repo == null) {
            return Optional.empty();
        }
        String local = heads.get(repo);
        return local != null ? Optional.of(local) : elsewhere(repo).map(IndexActivityStore.Active::head);
    }

    /** Asks a running index of {@code repo} to take {@code path} next; ignored when the repo is not building here. */
    public void prioritize(String repo, String path) {
        if (repo != null && running.containsKey(repo) && path != null) {
            priority.computeIfAbsent(repo, r -> new ConcurrentLinkedQueue<>()).add(path);
        }
    }

    public String pollPriority(String repo) {
        Queue<String> q = priority.get(repo);
        return q == null ? null : q.poll();
    }

    public boolean isBuilding(String repo) {
        return repo != null && (running.containsKey(repo) || elsewhere(repo).isPresent());
    }

    /** Another instance indexing {@code repo}, cached for {@code cacheMs} (callers ask on every read). */
    private Optional<IndexActivityStore.Active> elsewhere(String repo) {
        if (store == null) {
            return Optional.empty();
        }
        long now = clock.getAsLong();
        long[] at = remoteCheckedAt.computeIfAbsent(repo, r -> new long[] {Long.MIN_VALUE});
        if (cacheMs > 0 && now - at[0] < cacheMs && remote.containsKey(repo)) {
            return remote.get(repo);
        }
        Optional<IndexActivityStore.Active> found;
        try {
            found = store.activeElsewhere(repo, holder, now - ttlMs);
        } catch (RuntimeException e) {
            found = Optional.empty();   // a store outage must not block reads
        }
        remote.put(repo, found);
        at[0] = now;
        return found;
    }

    private void shared(Runnable write) {
        if (store == null) {
            return;
        }
        try {
            write.run();
        } catch (RuntimeException e) {
            LOG.debug("shared index activity not written: {}", e.toString());
        }
    }
}
