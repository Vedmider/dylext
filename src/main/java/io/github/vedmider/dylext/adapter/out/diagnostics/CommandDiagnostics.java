package io.github.vedmider.dylext.adapter.out.diagnostics;

import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Runs one configured analyzer command that writes SARIF to stdout (S4.4). */
public class CommandDiagnostics implements DiagnosticsPort {

    private static final int CACHE = 64;
    private static final String FILES = "{files}";

    private final List<String> command;
    private final Duration deadline;
    private final Map<String, CompletableFuture<Run>> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CompletableFuture<Run>> eldest) {
            return size() > CACHE;
        }
    };
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "dylext-diagnostics");
        t.setDaemon(true);
        return t;
    });

    public CommandDiagnostics(List<String> command, Duration deadline) {
        this.command = command == null ? List.of() : command.stream().filter(s -> s != null && !s.isBlank()).toList();
        this.deadline = deadline;
    }

    @Override
    public Duration deadline() {
        return deadline;
    }

    @Override
    public Run run(String root, List<String> files, String key, Duration wait) {
        if (command.isEmpty()) {
            return new Run(Status.NONE, null, "no analyzer configured");
        }
        CompletableFuture<Run> f;
        synchronized (cache) {
            f = cache.computeIfAbsent(key, k -> CompletableFuture.supplyAsync(() -> exec(root, files), pool));
        }
        try {
            Run r = f.get(Math.max(1, wait.toMillis()), TimeUnit.MILLISECONDS);
            if (r.status() == Status.FAILED) {
                synchronized (cache) {
                    cache.remove(key, f);
                }
            }
            return r;
        } catch (TimeoutException e) {
            return new Run(Status.RUNNING, null, "running");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Run(Status.RUNNING, null, "running");
        } catch (ExecutionException e) {
            synchronized (cache) {
                cache.remove(key, f);
            }
            return new Run(Status.FAILED, null, String.valueOf(e.getCause()));
        }
    }

    private Run exec(String root, List<String> files) {
        List<String> args = new ArrayList<>();
        for (String a : command) {
            if (a.equals(FILES)) {
                args.addAll(files);
            } else {
                args.add(a);
            }
        }
        Process p;
        try {
            p = new ProcessBuilder(args).directory(new File(root)).redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            return new Run(Status.FAILED, null, "cannot start analyzer: " + e.getMessage());
        }
        try (InputStream out = p.getInputStream()) {
            CompletableFuture<String> stdout = CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(out.readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    return "";
                }
            }, pool);
            // a hung analyzer is killed after 6 deadlines so background runs cannot pile up
            if (!p.waitFor(deadline.toMillis() * 6, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return new Run(Status.FAILED, null, "killed after " + deadline.multipliedBy(6));
            }
            String text = stdout.get(5, TimeUnit.SECONDS).strip();
            if (text.startsWith("{")) {
                return new Run(Status.DONE, text, null);   // linters exit non-zero when they find something
            }
            return new Run(Status.FAILED, null, "exit " + p.exitValue() + " without SARIF output");
        } catch (Exception e) {
            p.destroyForcibly();
            return new Run(Status.FAILED, null, String.valueOf(e));
        }
    }
}
