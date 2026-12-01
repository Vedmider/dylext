package io.github.vedmider.dylext.application;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** Which repos are being (re)indexed right now, the commit being built, and which files callers want first (S2.11). */
@Component
public class IndexActivity {

    private final ConcurrentMap<String, AtomicInteger> running = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, String> heads = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, java.util.Queue<String>> priority = new ConcurrentHashMap<>();

    public void begin(String repo) {
        begin(repo, null);
    }

    /** {@code head}: the commit being indexed, reported as the revision of partial answers (specs/S2.11). */
    public void begin(String repo, String head) {
        running.computeIfAbsent(repo, r -> new AtomicInteger()).incrementAndGet();
        if (head != null) {
            heads.put(repo, head);
        }
    }

    public void end(String repo) {
        AtomicInteger left = running.computeIfPresent(repo, (r, n) -> n.decrementAndGet() <= 0 ? null : n);
        if (left == null) {
            heads.remove(repo);
            priority.remove(repo);
        }
    }

    public java.util.Optional<String> buildingHead(String repo) {
        return java.util.Optional.ofNullable(repo == null ? null : heads.get(repo));
    }

    /** Asks a running index of {@code repo} to take {@code path} next; ignored when the repo is not building. */
    public void prioritize(String repo, String path) {
        if (isBuilding(repo) && path != null) {
            priority.computeIfAbsent(repo, r -> new java.util.concurrent.ConcurrentLinkedQueue<>()).add(path);
        }
    }

    public String pollPriority(String repo) {
        java.util.Queue<String> q = priority.get(repo);
        return q == null ? null : q.poll();
    }

    public boolean isBuilding(String repo) {
        return repo != null && running.containsKey(repo);
    }
}
