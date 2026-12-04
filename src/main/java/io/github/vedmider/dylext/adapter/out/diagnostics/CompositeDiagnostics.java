package io.github.vedmider.dylext.adapter.out.diagnostics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsCacheStore;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Several named analyzers run concurrently (at most 2 at a time); their SARIF runs are merged (S5.23). */
public class CompositeDiagnostics implements DiagnosticsPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int CONCURRENCY = 2;

    private final List<CommandDiagnostics> analyzers;
    private final Duration deadline;
    private final ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY, r -> {
        Thread t = new Thread(r, "dylext-diagnostics-fanout");
        t.setDaemon(true);
        return t;
    });

    public CompositeDiagnostics(List<CommandDiagnostics> analyzers, Duration deadline) {
        this.analyzers = List.copyOf(analyzers);
        this.deadline = deadline;
    }

    /** {@code analyzers}: name -> command; {@code store} null = in-memory cache only. */
    public static DiagnosticsPort of(Map<String, List<String>> analyzers, Duration deadline, DiagnosticsCacheStore store) {
        return of(analyzers, deadline, store, CommandDiagnostics.sandboxEnv(System.getenv(), Set.of()));
    }

    public static DiagnosticsPort of(Map<String, List<String>> analyzers, Duration deadline, DiagnosticsCacheStore store,
                                     Map<String, String> env) {
        List<CommandDiagnostics> each = new ArrayList<>();
        analyzers.forEach((name, cmd) -> {
            if (cmd != null && cmd.stream().anyMatch(a -> a != null && !a.isBlank())) {
                each.add(new CommandDiagnostics(name, cmd, deadline, store, env));
            }
        });
        return each.size() == 1 ? each.get(0) : new CompositeDiagnostics(each, deadline);
    }

    @Override
    public Duration deadline() {
        return deadline;
    }

    @Override
    public Run run(String root, List<String> files, String key, Duration wait) {
        if (analyzers.isEmpty()) {
            return new Run(Status.NONE, null, "no analyzer configured");
        }
        List<CompletableFuture<Run>> runs = analyzers.stream()
                .map(a -> CompletableFuture.supplyAsync(() -> a.run(root, files, key, wait), pool)).toList();
        ArrayNode merged = JSON.createArrayNode();
        List<String> problems = new ArrayList<>();
        boolean running = false;
        for (int i = 0; i < runs.size(); i++) {
            String name = analyzers.get(i).name();
            Run r = runs.get(i).join();
            switch (r.status()) {
                case DONE -> {
                    try {
                        JSON.readTree(r.sarif()).path("runs").forEach(merged::add);
                    } catch (Exception e) {
                        problems.add(name + ": unreadable SARIF");
                    }
                }
                case RUNNING -> running = true;
                case FAILED -> problems.add(name + ": " + r.reason());
                default -> { }
            }
        }
        if (running) {
            return new Run(Status.RUNNING, null, "running");
        }
        if (merged.isEmpty() && !problems.isEmpty()) {
            return new Run(Status.FAILED, null, String.join("; ", problems));
        }
        ObjectNode log = JSON.createObjectNode();
        log.put("version", "2.1.0");
        log.set("runs", merged);
        return new Run(Status.DONE, log.toString(), problems.isEmpty() ? null : String.join("; ", problems));
    }
}
