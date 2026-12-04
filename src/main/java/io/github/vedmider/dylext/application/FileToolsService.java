package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.stereotype.Service;

/** find_files, read_file and search_text over the repo's working files (specs/S5.34). */
@Service
public class FileToolsService implements FileToolsUseCase {

    private static final int DEFAULT_FILES = 200;
    private static final int MAX_FILES = 1000;
    private static final int MAX_LINES = 2000;
    private static final int DEFAULT_HITS = 50;
    private static final int MAX_HITS = 500;
    private static final int TEXT_CAP = 200;
    private static final long MAX_FILE_BYTES = 1024 * 1024;
    private static final long BUDGET_NANOS = 5_000_000_000L;
    private static final int SNIFF = 8000;
    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern TOP_KEY = Pattern.compile("^([A-Za-z0-9_.-]+)\\s*[:=]");

    private final DigestStore store;
    private final VcsClient vcs;
    private final FreshnessGate freshness;
    private final LedgerUseCase ledger;

    public FileToolsService(DigestStore store, VcsClient vcs, FreshnessGate freshness, LedgerUseCase ledger) {
        this.store = store;
        this.vcs = vcs;
        this.freshness = freshness;
        this.ledger = ledger;
    }

    @Override
    public FoundFiles findFiles(String repo, String pattern, int limit) {
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("missing required argument: pattern");
        }
        int cap = cap(limit, DEFAULT_FILES, MAX_FILES);
        boolean glob = pattern.contains("*") || pattern.contains("?") || pattern.contains("[");
        PathMatcher matcher = glob ? FileSystems.getDefault().getPathMatcher("glob:" + pattern) : null;
        String needle = pattern.toLowerCase(Locale.ROOT);
        boolean byName = glob && !pattern.contains("/");   // like find -name: a glob without '/' is a file name
        List<String> hits = workingFiles(repo).stream()
                .filter(f -> glob ? matcher.matches(byName ? Path.of(f).getFileName() : Path.of(f))
                        : f.toLowerCase(Locale.ROOT).contains(needle))
                .sorted().toList();
        return new FoundFiles(hits.size() > cap ? hits.subList(0, cap) : hits, hits.size() > cap);
    }

    @Override
    public FileLines readFile(String repo, String path, int from, int to) {
        String root = root(repo);
        Path file = inside(root, path);
        byte[] bytes = readChecked(root, file);
        if (binary(bytes)) {
            throw new IllegalArgumentException("binary file: " + path);
        }
        List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
        int start = Math.max(1, from <= 0 ? 1 : from);
        int end = Math.min(lines.size(), to <= 0 ? lines.size() : to);
        end = Math.min(end, start + MAX_LINES - 1);
        String text = start > end ? "" : String.join("\n", lines.subList(start - 1, end));
        Path base = Path.of(root).toAbsolutePath().normalize();
        String rel = base.relativize(base.resolve(path.replace('\\', '/')).normalize()).toString().replace('\\', '/');
        boolean dirty = vcs.workingChanges(root, rel).stream().anyMatch(c -> c.path().equals(rel));
        ledger.recordServed(null, "read_file", text, String.join("\n", lines));
        return new FileLines(rel, start, end, lines.size(), store.repoCursor(repo).orElse(null), dirty, text);
    }

    @Override
    public TextHits searchText(String repo, String query, boolean regex, String pathPrefix, int limit) {
        if (query == null || query.isEmpty()) {
            throw new IllegalArgumentException("missing required argument: query");
        }
        Pattern pattern;
        try {
            pattern = regex ? Pattern.compile(query) : null;
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("invalid regex: " + e.getDescription());
        }
        int cap = cap(limit, DEFAULT_HITS, MAX_HITS);
        String root = root(repo);
        String prefix = pathPrefix == null ? "" : pathPrefix.replace('\\', '/').replaceAll("^\\./|^/+", "");
        List<TextHit> hits = new ArrayList<>();
        boolean truncated = false;
        int searched = 0;
        long deadline = System.nanoTime() + BUDGET_NANOS;
        for (String rel : workingFiles(repo)) {
            if (!rel.startsWith(prefix)) {
                continue;
            }
            if (System.nanoTime() > deadline) {
                truncated = true;
                break;
            }
            Path file = Path.of(root).resolve(rel);
            byte[] bytes;
            try {
                if (Files.size(file) > MAX_FILE_BYTES) {
                    continue;
                }
                bytes = Files.readAllBytes(file);
            } catch (IOException e) {
                continue;
            }
            if (binary(bytes)) {
                continue;
            }
            searched++;
            List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
            List<Symbol> symbols = null;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                boolean match = pattern != null ? pattern.matcher(line).find() : line.contains(query);
                if (!match) {
                    continue;
                }
                if (hits.size() == cap) {
                    truncated = true;
                    break;
                }
                if (symbols == null && isCode(rel)) {
                    symbols = store.symbolsInFile(repo, rel);
                }
                String text = line.strip();
                hits.add(new TextHit(rel, i + 1, text.length() > TEXT_CAP ? text.substring(0, TEXT_CAP) : text,
                        section(rel, lines, i, symbols)));
            }
            if (truncated && hits.size() == cap) {
                break;
            }
        }
        return new TextHits(hits, truncated, searched);
    }

    /** The enclosing symbol (code), heading (Markdown), top-level key (YAML/properties) or statement start (SQL). */
    static String section(String rel, List<String> lines, int index, List<Symbol> symbols) {
        String lower = rel.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
            for (int i = index; i >= 0; i--) {
                Matcher m = HEADING.matcher(lines.get(i));
                if (m.matches()) {
                    return m.group(1);
                }
            }
            return null;
        }
        if (lower.endsWith(".yml") || lower.endsWith(".yaml") || lower.endsWith(".properties")) {
            for (int i = index; i >= 0; i--) {
                Matcher m = TOP_KEY.matcher(lines.get(i));
                if (m.find()) {
                    return m.group(1);
                }
            }
            return null;
        }
        if (lower.endsWith(".sql")) {
            int start = index;
            while (start > 0 && !lines.get(start - 1).strip().endsWith(";")) {
                start--;
            }
            for (int i = start; i <= index; i++) {
                String s = lines.get(i).strip();
                if (!s.isEmpty() && !s.startsWith("--")) {
                    return s.length() > TEXT_CAP ? s.substring(0, TEXT_CAP) : s;
                }
            }
            return null;
        }
        if (symbols == null) {
            return null;
        }
        int line = index + 1;
        return symbols.stream().filter(s -> s.kind() != SymbolKind.MODULE && s.startLine() <= line && line <= s.endLine())
                .min(Comparator.comparingInt(s -> s.endLine() - s.startLine())).map(Symbol::name).orElse(null);
    }

    private List<String> workingFiles(String repo) {
        String root = root(repo);
        return vcs.listWorkingFiles(root).orElseGet(() -> walk(root));
    }

    private static List<String> walk(String root) {
        Path base = Path.of(root);
        try (var s = Files.walk(base)) {
            return s.filter(Files::isRegularFile).map(p -> base.relativize(p).toString().replace('\\', '/'))
                    .filter(p -> !p.startsWith(".git/")).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private String root(String repo) {
        String root = store.repoRoot(repo).orElseThrow(() -> new DylextToolException(ErrorCode.INVALID_SCOPE,
                "repo not indexed: " + repo + " - call index {repo, root} first"));
        freshness.ensureFresh(repo);
        return root;
    }

    private static Path inside(String root, String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("missing required argument: path");
        }
        return realInside(root, path.replace('\\', '/'));
    }

    /** The real path of {@code rel} if it is a regular file inside the repo's real root (S5.32 UC-G32.9). */
    static Path realInside(String root, String rel) {
        try {
            Path base = Path.of(root).toRealPath();
            Path lexical = base.resolve(rel).normalize();
            if (lexical.startsWith(base)) {
                Path real = lexical.toRealPath();
                if (real.startsWith(base) && Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
                    return real;
                }
            }
        } catch (IOException | InvalidPathException e) {
            // reported as out of scope below
        }
        throw new DylextToolException(ErrorCode.INVALID_SCOPE, "path is outside the repo or not a file: " + rel);
    }

    /** Reads a path from {@link #realInside} without following a link swapped in since, then re-checks it. */
    static byte[] readChecked(String root, Path real) {
        try (SeekableByteChannel ch = Files.newByteChannel(real, Set.of(StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS))) {
            if (ch.size() > MAX_FILE_BYTES * 8) {
                throw new IllegalArgumentException("file too large to read: " + real.getFileName());
            }
            byte[] bytes = new byte[(int) ch.size()];
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            while (buf.hasRemaining() && ch.read(buf) > 0) {
                // fill
            }
            if (!real.toRealPath().equals(real) || !real.startsWith(Path.of(root).toRealPath())) {
                throw new IOException("moved out of the repo while reading");
            }
            return buf.position() == bytes.length ? bytes : Arrays.copyOf(bytes, buf.position());
        } catch (IOException e) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "unreadable file: " + real.getFileName());
        }
    }

    private static boolean binary(byte[] bytes) {
        for (int i = 0; i < Math.min(bytes.length, SNIFF); i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCode(String rel) {
        String lower = rel.toLowerCase(Locale.ROOT);
        return lower.endsWith(".java") || lower.endsWith(".py") || lower.endsWith(".go") || lower.endsWith(".ts")
                || lower.endsWith(".tsx") || lower.endsWith(".js") || lower.endsWith(".jsx");
    }

    private static int cap(int requested, int def, int max) {
        return requested <= 0 ? def : Math.min(requested, max);
    }
}
