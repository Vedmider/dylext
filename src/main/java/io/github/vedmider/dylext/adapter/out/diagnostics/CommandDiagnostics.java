package io.github.vedmider.dylext.adapter.out.diagnostics;

import java.util.regex.Pattern;
import java.util.Optional;
import java.util.Set;
import java.nio.file.Path;
import java.nio.file.Files;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsCacheStore;
import io.github.vedmider.dylext.domain.model.Hashing;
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

    private static final int REASON_CAP = 200;
    private static final Pattern SECRET_PAIR = Pattern.compile(
            "(?i)\\b([\\w.-]*(?:token|secret|password|passwd|apikey|api_key|key))(\\s*[=:]\\s*)\\S+");
    private static final Pattern OPAQUE = Pattern.compile("[A-Za-z0-9+/_=-]{24,}");

    private final String name;
    private final List<String> command;
    private final Duration deadline;
    private final DiagnosticsCacheStore store;
    private final String configHash;
    private final Map<String, String> env;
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
        this("default", command, deadline, null);
    }

    /** {@code store} null = in-memory cache only (S5.23). */
    public CommandDiagnostics(String name, List<String> command, Duration deadline, DiagnosticsCacheStore store) {
        this(name, command, deadline, store, sandboxEnv(System.getenv(), Set.of()));
    }

    /** {@code env}: the analyzer's whole environment, see {@link #sandboxEnv} (S5.32 UC-G32.7). */
    public CommandDiagnostics(String name, List<String> command, Duration deadline, DiagnosticsCacheStore store,
                              Map<String, String> env) {
        this.env = Map.copyOf(env);
        this.name = name;
        this.command = command == null ? List.of() : command.stream().filter(s -> s != null && !s.isBlank()).toList();
        this.deadline = deadline;
        this.store = store;
        this.configHash = Hashing.sha256(String.join("\u0000", this.command)).substring(0, 16);
    }

    public String name() {
        return name;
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
        String cacheKey = key + "|" + configHash;   // S5.23: a changed command never reuses an old result
        if (store != null) {
            Optional<String> stored = safeFind(cacheKey);
            if (stored.isPresent()) {
                return new Run(Status.DONE, stored.get(), null);
            }
        }
        CompletableFuture<Run> f;
        synchronized (cache) {
            f = cache.computeIfAbsent(cacheKey, k -> CompletableFuture.supplyAsync(() -> {
                Run r = exec(root, files);
                if (r.status() == Status.DONE && store != null) {
                    safeSave(cacheKey, r.sarif());
                }
                return r;
            }, pool));
        }
        try {
            Run r = f.get(Math.max(1, wait.toMillis()), TimeUnit.MILLISECONDS);
            if (r.status() == Status.FAILED) {
                synchronized (cache) {
                    cache.remove(cacheKey, f);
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
                cache.remove(cacheKey, f);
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
        Path stderr;
        try {
            stderr = Files.createTempFile("dylext-analyzer-", ".err");
            ProcessBuilder pb = new ProcessBuilder(args).directory(new File(root)).redirectError(stderr.toFile());
            pb.environment().clear();
            pb.environment().putAll(env);
            p = pb.start();
        } catch (IOException e) {
            return new Run(Status.FAILED, null, "cannot start analyzer: " + e.getMessage());
        }
        try {
            return collect(p, stderr);
        } finally {
            try {
                Files.deleteIfExists(stderr);
            } catch (IOException ignored) {
                // a leftover temp file is harmless
            }
        }
    }

    private Run collect(Process p, Path stderr) {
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
            String err = firstLine(stderr);
            return new Run(Status.FAILED, null, "exit " + p.exitValue() + " without SARIF output"
                    + (err == null ? "" : ": " + err));
        } catch (Exception e) {
            p.destroyForcibly();
            return new Run(Status.FAILED, null, String.valueOf(e));
        }
    }

    /** Variables an analyzer may see; everything else of the server (DB, tokens, keys) is withheld. */
    static final Set<String> ENV_ALLOW = Set.of("PATH", "HOME", "USER", "LANG", "LC_ALL", "LC_CTYPE", "TZ", "TMPDIR",
            "JAVA_HOME", "GOROOT", "GOPATH", "GOCACHE", "GOPROXY", "GOFLAGS", "PYTHONPATH", "VIRTUAL_ENV", "NODE_PATH");

    public static Map<String, String> sandboxEnv(Map<String, String> parent, Set<String> extraAllowed) {
        Map<String, String> out = new LinkedHashMap<>();
        parent.forEach((k, v) -> {
            if (v != null && (ENV_ALLOW.contains(k) || extraAllowed.contains(k))) {
                out.put(k, v);
            }
        });
        return out;
    }

    private Optional<String> safeFind(String key) {
        try {
            return store.find(key);
        } catch (RuntimeException e) {
            return Optional.empty();   // the persisted cache is an optimization
        }
    }

    private void safeSave(String key, String sarif) {
        try {
            store.save(key, sarif);
        } catch (RuntimeException ignored) {
            // the persisted cache is an optimization
        }
    }

    /** The first non-blank stderr line, secrets redacted, at most {@value #REASON_CAP} chars (S5.23). */
    static String firstLine(Path stderr) {
        try (var lines = Files.lines(stderr, StandardCharsets.UTF_8)) {
            return lines.map(String::strip).filter(l -> !l.isEmpty()).findFirst().map(CommandDiagnostics::redact)
                    .orElse(null);
        } catch (IOException | java.io.UncheckedIOException e) {
            return null;
        }
    }

    static String redact(String line) {
        String r = SECRET_PAIR.matcher(line).replaceAll("$1$2***");
        r = OPAQUE.matcher(r).replaceAll("***");
        return r.length() > REASON_CAP ? r.substring(0, REASON_CAP) : r;
    }
}
