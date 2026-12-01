package io.github.vedmider.dylext.application;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** Which repos are being (re)indexed right now; workflows refuse to read a half-built index (INDEX_NOT_READY). */
@Component
public class IndexActivity {

    private final ConcurrentMap<String, AtomicInteger> running = new ConcurrentHashMap<>();

    public void begin(String repo) {
        running.computeIfAbsent(repo, r -> new AtomicInteger()).incrementAndGet();
    }

    public void end(String repo) {
        running.computeIfPresent(repo, (r, n) -> n.decrementAndGet() <= 0 ? null : n);
    }

    public boolean isBuilding(String repo) {
        return repo != null && running.containsKey(repo);
    }
}
