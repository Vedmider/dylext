package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.port.out.ChangeSetStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import io.github.vedmider.dylext.domain.model.ChangeSet;
import io.github.vedmider.dylext.domain.model.ChangeSet.ChangedFile;
import io.github.vedmider.dylext.domain.model.ChangeSet.SymbolChange;
import io.github.vedmider.dylext.domain.model.Hashing;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.github.vedmider.dylext.domain.port.out.VcsClient.FileDiff;
import io.github.vedmider.dylext.domain.port.out.VcsClient.Hunk;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/** Git Change Analyzer: maps a commit's or the working tree's hunks to symbols of the old and new file (S4.1). */
@Service
public class ChangeSetService implements ChangeSetUseCase {

    private final DigestStore store;
    private final VcsClient vcs;
    private final LanguageRouter router;

    private final SnapshotStore snapshots;
    private final ChangeSetStore changeSets;
    private final Duration ttl;

    public ChangeSetService(DigestStore store, VcsClient vcs, LanguageRouter router) {
        this(store, vcs, router, null, null, Duration.ofHours(24));
    }

    @Autowired
    public ChangeSetService(DigestStore store, VcsClient vcs, LanguageRouter router, SnapshotStore snapshots,
                            ChangeSetStore changeSets, @Value("${dylext.changeset.ttl:PT24H}") Duration ttl) {
        this.store = store;
        this.vcs = vcs;
        this.router = router;
        this.snapshots = snapshots;
        this.changeSets = changeSets;
        this.ttl = ttl;
    }

    @Override
    public ChangeSet build(String repo, String mode, String commit) {
        String root = rootOf(repo);
        String m = mode == null || mode.isBlank() ? ChangeSet.WORKING_TREE : mode;
        String base;
        String head;
        switch (m) {
            case ChangeSet.WORKING_TREE -> {
                base = vcs.resolve(root, "HEAD");
                head = null;
            }
            case ChangeSet.COMMIT -> {
                String rev = commit == null || commit.isBlank() ? "HEAD" : commit;
                head = vcs.resolve(root, rev);
                if (head == null) {
                    throw new IllegalArgumentException("commit does not resolve: " + rev);
                }
                base = vcs.firstParent(root, head);
            }
            default -> throw new IllegalArgumentException("mode must be commit or working_tree, was: " + m);
        }

        return assemble(repo, root, m, base, head);
    }

    @Override
    public ChangeSet buildPullRequest(String repo, String baseRef, String headRef) {
        String root = rootOf(repo);
        if (baseRef == null || baseRef.isBlank()) {
            throw new IllegalArgumentException("missing required argument: baseRef");
        }
        String h = headRef == null || headRef.isBlank() ? "HEAD" : headRef;
        String baseSha = vcs.resolve(root, baseRef);
        String headSha = vcs.resolve(root, h);
        if (baseSha == null || headSha == null) {
            throw new IllegalArgumentException("ref does not resolve: " + (baseSha == null ? baseRef : h));
        }
        String mb = vcs.mergeBase(root, baseSha, headSha);
        if (mb == null) {
            throw new IllegalArgumentException("no common ancestor of " + baseRef + " and " + h);
        }
        return assemble(repo, root, ChangeSet.PR_CUMULATIVE, mb, headSha);
    }

    @Override
    public ChangeSet buildRange(String repo, String base, String head) {
        String root = rootOf(repo);
        String b = vcs.resolve(root, base);
        String h = vcs.resolve(root, head);
        if (b == null || h == null) {
            throw new IllegalArgumentException("revision does not resolve: " + (b == null ? base : head));
        }
        return assemble(repo, root, "range", b, h);
    }

    private String rootOf(String repo) {
        return store.repoRoot(repo).orElseThrow(() -> new NoSuchElementException(
                "repo not indexed: " + repo + " - call index {repo, root} first"));
    }

    private ChangeSet assemble(String repo, String root, String m, String base, String head) {
        List<FileDiff> diffs = vcs.diff(root, base, head);
        StringBuilder identity = new StringBuilder(repo).append('|').append(m).append('|').append(base)
                .append('|').append(head);
        List<ChangedFile> files = new ArrayList<>();
        List<String> affected = new ArrayList<>();
        for (FileDiff d : diffs) {
            identity.append('|').append(d.changeType()).append(':').append(d.oldPath()).append('>')
                    .append(d.newPath()).append(d.hunks());
            String newText = d.newPath() == null ? null : vcs.readFile(root, head, d.newPath());
            if (head == null) {
                identity.append('#').append(newText == null ? "-" : Hashing.sha256(newText));
            }
            ChangedFile f = mapFile(repo, root, base, d, newText);
            files.add(f);
            for (SymbolChange s : f.symbols()) {
                affected.add("removed".equals(s.symbolChange()) ? s.beforeId() : s.afterId());
            }
        }
        ChangeSet cs = new ChangeSet(Hashing.sha256(identity.toString()), repo, m, base, head,
                head == null && !files.isEmpty(), files, affected).withSnapshotId(readySnapshot(repo, root, base, head));
        if (changeSets != null) {
            changeSets.save(cs, ttl);
        }
        return cs;
    }

    @Override
    public java.util.Optional<ChangeSet> find(String changesetId) {
        return changeSets == null || changesetId == null ? java.util.Optional.empty() : changeSets.find(changesetId);
    }

    // The after-state: head with a clean tree, or HEAD plus the current worktree fingerprint for working_tree.
    private String readySnapshot(String repo, String root, String base, String head) {
        if (snapshots == null) {
            return null;
        }
        try {
            String fingerprint = head == null ? new WorktreeFingerprint(vcs).of(root) : null;
            return snapshots.findByIdentity(repo, head == null ? base : head, fingerprint)
                    .filter(s -> s.status() == io.github.vedmider.dylext.domain.model.Snapshot.Status.READY)
                    .map(io.github.vedmider.dylext.domain.model.Snapshot::snapshotId).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private ChangedFile mapFile(String repo, String root, String base, FileDiff d, String newText) {
        String path = d.newPath() != null ? d.newPath() : d.oldPath();
        if (d.binary()) {
            return unmapped(d, "binary");
        }
        LanguageRouter.Routing routing = router.route(path);
        if (routing.route() == LanguageRouter.Route.UNREACHABLE) {
            return unmapped(d, "parser_unreachable");
        }
        if (routing.route() != LanguageRouter.Route.PARSE) {
            return unmapped(d, "unsupported");
        }
        String oldText = d.oldPath() == null || base == null ? null : vcs.readFile(root, base, d.oldPath());
        List<Symbol> oldSyms = oldText == null ? List.of() : routing.extractor().extract(repo, d.oldPath(), oldText);
        List<Symbol> newSyms = newText == null ? List.of() : routing.extractor().extract(repo, d.newPath(), newText);
        boolean moved = d.oldPath() != null && d.newPath() != null && !d.oldPath().equals(d.newPath());

        Set<Symbol> touchedOld = new LinkedHashSet<>();
        Set<Symbol> touchedNew = new LinkedHashSet<>();
        if (moved) {
            touchedOld.addAll(nonModule(oldSyms));
            touchedNew.addAll(nonModule(newSyms));
        }
        for (Hunk h : d.hunks()) {
            for (int line = h.oldStart(); line < h.oldStart() + h.oldCount(); line++) {
                addIfPresent(touchedOld, innermost(oldSyms, line));
            }
            for (int line = h.newStart(); line < h.newStart() + h.newCount(); line++) {
                addIfPresent(touchedNew, innermost(newSyms, line));
            }
        }
        List<SymbolChange> changes = classify(touchedOld, touchedNew, oldSyms, newSyms, lines(oldText),
                lines(newText), moved);
        changes.sort(Comparator.comparing((SymbolChange c) -> c.startLine() == null ? Integer.MAX_VALUE
                : c.startLine()).thenComparing(c -> Objects.toString(c.beforeId(), "")));
        return new ChangedFile(d.changeType(), d.oldPath(), d.newPath(), d.hunks(), changes, null);
    }

    private static ChangedFile unmapped(FileDiff d, String reason) {
        return new ChangedFile(d.changeType(), d.oldPath(), d.newPath(), d.hunks(), List.of(), reason);
    }

    private static List<Symbol> nonModule(List<Symbol> syms) {
        List<Symbol> out = syms.stream().filter(s -> s.kind() != SymbolKind.MODULE).toList();
        return out.isEmpty() ? syms : out;
    }

    private static void addIfPresent(Set<Symbol> set, Symbol s) {
        if (s != null) {
            set.add(s);
        }
    }

    /** Smallest symbol containing the line; a MODULE only when nothing else contains it. */
    private static Symbol innermost(List<Symbol> syms, int line) {
        Symbol best = null;
        for (Symbol s : syms) {
            if (line < s.startLine() || line > s.endLine()) {
                continue;
            }
            if (best == null || rank(s) < rank(best)
                    || rank(s) == rank(best) && depth(s) > depth(best)) {
                best = s;
            }
        }
        return best;
    }

    private static long rank(Symbol s) {
        long span = (long) s.endLine() - s.startLine();
        return s.kind() == SymbolKind.MODULE ? Long.MAX_VALUE : span;
    }

    private static int depth(Symbol s) {
        return s.symbolPath() == null ? 0 : s.symbolPath().length();
    }

    /** Touched symbols of either side are paired against ALL symbols of the other side. */
    private static List<SymbolChange> classify(Set<Symbol> touchedOld, Set<Symbol> touchedNew,
                                               List<Symbol> allOld, List<Symbol> allNew,
                                               List<String> oldLines, List<String> newLines, boolean moved) {
        Map<String, Symbol> olds = new LinkedHashMap<>();
        touchedOld.forEach(s -> olds.put(s.symbolPath(), s));
        Map<String, Symbol> news = new LinkedHashMap<>();
        touchedNew.forEach(s -> news.put(s.symbolPath(), s));
        for (Symbol o : touchedOld) {
            counterpart(allNew, olds, o).ifPresent(n -> news.putIfAbsent(n.symbolPath(), n));
        }
        for (Symbol n : touchedNew) {
            counterpart(allOld, news, n).ifPresent(o -> olds.putIfAbsent(o.symbolPath(), o));
        }
        List<SymbolChange> out = new ArrayList<>();

        for (Symbol n : new ArrayList<>(news.values())) {
            Symbol o = olds.get(n.symbolPath());
            if (o == null) {
                o = uniqueByName(olds, news, n);
            }
            if (o != null) {
                olds.remove(o.symbolPath());
                news.remove(n.symbolPath());
                String change = pairedChange(o, n, oldLines, newLines, moved);
                if (change != null) {
                    out.add(change(change, o, n));
                }
            }
        }
        for (Symbol n : new ArrayList<>(news.values())) {
            Symbol o = renamedFrom(olds, n, oldLines, newLines);
            if (o != null) {
                olds.remove(o.symbolPath());
                news.remove(n.symbolPath());
                out.add(change("renamed", o, n));
            }
        }
        news.values().forEach(n -> out.add(change("added", null, n)));
        olds.values().forEach(o -> out.add(change("removed", o, null)));
        return out;
    }

    private static java.util.Optional<Symbol> counterpart(List<Symbol> other, Map<String, Symbol> sameSide,
                                                         Symbol s) {
        java.util.Optional<Symbol> exact = other.stream()
                .filter(x -> Objects.equals(x.symbolPath(), s.symbolPath())).findFirst();
        if (exact.isPresent()) {
            return exact;
        }
        List<Symbol> byName = other.stream().filter(x -> sameSlot(x, s)).toList();
        long mine = sameSide.values().stream().filter(x -> sameSlot(x, s)).count();
        return byName.size() == 1 && mine == 1 ? java.util.Optional.of(byName.get(0)) : java.util.Optional.empty();
    }

    /** An overload-free name match within the same parent pairs a symbol whose parameter list changed. */
    private static Symbol uniqueByName(Map<String, Symbol> olds, Map<String, Symbol> news, Symbol n) {
        List<Symbol> o = olds.values().stream().filter(s -> sameSlot(s, n)).toList();
        long sameNew = news.values().stream().filter(s -> sameSlot(s, n)).count();
        return o.size() == 1 && sameNew == 1 ? o.get(0) : null;
    }

    private static boolean sameSlot(Symbol a, Symbol b) {
        return a.kind() == b.kind() && Objects.equals(a.name(), b.name()) && parent(a).equals(parent(b));
    }

    private static String parent(Symbol s) {
        int hash = s.symbolPath() == null ? -1 : s.symbolPath().lastIndexOf('#');
        return hash < 0 ? "" : s.symbolPath().substring(0, hash);
    }

    private static String pairedChange(Symbol o, Symbol n, List<String> oldLines, List<String> newLines,
                                       boolean moved) {
        if (!Objects.equals(o.signature(), n.signature())) {
            return "signature_changed";
        }
        if (!text(oldLines, o).equals(text(newLines, n))) {
            return "body_changed";
        }
        return moved ? "moved" : null;
    }

    static final double RENAME_SIMILARITY = 0.8;
    static final int MIN_FUZZY_TOKENS = 30;   // a one-line body changes 20% with any edit: only an exact match counts

    // S5.21: same parent and kind, body (old name -> new) >= 80% token-similar (Dice), best match unique.
    private static Symbol renamedFrom(Map<String, Symbol> olds, Symbol n, List<String> oldLines,
                                      List<String> newLines) {
        if (n.name() == null || n.name().isBlank()) {
            return null;
        }
        Symbol match = null;
        double best = 0;
        boolean tie = false;
        for (Symbol o : olds.values()) {
            if (o.kind() != n.kind() || o.name() == null || o.name().isBlank() || !parent(o).equals(parent(n))) {
                continue;
            }
            String oldBody = text(oldLines, o).replace(o.name(), n.name());
            String newBody = text(newLines, n);
            List<String> ot = tokens(oldBody);
            List<String> nt = tokens(newBody);
            double sim = oldBody.equals(newBody) ? 1.0
                    : Math.min(ot.size(), nt.size()) < MIN_FUZZY_TOKENS ? 0.0 : dice(ot, nt);
            if (sim < RENAME_SIMILARITY) {
                continue;
            }
            if (sim > best) {
                best = sim;
                match = o;
                tie = false;
            } else if (sim == best) {
                tie = true;
            }
        }
        return tie ? null : match;
    }

    static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*|\\d+|\\S").matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /** Multiset Dice coefficient: 2 |A ∩ B| / (|A| + |B|). */
    static double dice(List<String> a, List<String> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return 1.0;
        }
        Map<String, Integer> counts = new java.util.HashMap<>();
        a.forEach(t -> counts.merge(t, 1, Integer::sum));
        int common = 0;
        for (String t : b) {
            Integer c = counts.get(t);
            if (c != null && c > 0) {
                common++;
                counts.put(t, c - 1);
            }
        }
        return 2.0 * common / (a.size() + b.size());
    }

    private static SymbolChange change(String kind, Symbol before, Symbol after) {
        Symbol s = after != null ? after : before;
        return new SymbolChange(kind, s.kind().name(), s.name(), before == null ? null : before.id(),
                after == null ? null : after.id(), s.startLine(), s.endLine(), relationships(before),
                relationships(after));
    }

    private static List<String> relationships(Symbol s) {
        return s == null ? List.of() : s.callTargets().stream().filter(t -> t.startsWith("@")).toList();
    }

    private static List<String> lines(String text) {
        return text == null ? List.of() : text.lines().toList();
    }

    private static String text(List<String> lines, Symbol s) {
        int from = Math.max(0, s.startLine() - 1);
        int to = Math.min(lines.size(), s.endLine());
        return from >= to ? "" : String.join("\n", lines.subList(from, to)).strip();
    }
}
