package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Structural impact: callers + covering tests of a symbol, from the resolved call graph. */
@Service
public class ImpactService implements ImpactUseCase {

    private final DigestStore store;
    private final LedgerUseCase ledger;
    private final LanguageRouter languages;
    private final io.github.vedmider.dylext.domain.port.out.SignalStore signals;
    private final FreshnessGate freshness;
    private final io.github.vedmider.dylext.domain.port.out.Tokenizer tokenizer;
    private record FileTokens(long modified, long size, int tokens) {
    }
    private static final int FILE_TOKEN_CACHE = 4096;
    private final java.util.Map<Path, FileTokens> fileTokens = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<Path, FileTokens> eldest) {
                    return size() > FILE_TOKEN_CACHE;
                }
            });

    public ImpactService(DigestStore store, LedgerUseCase ledger, LanguageRouter languages,
                         io.github.vedmider.dylext.domain.port.out.SignalStore signals,
                         FreshnessGate freshness) {
        this(store, ledger, languages, signals, freshness, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ImpactService(DigestStore store, LedgerUseCase ledger, LanguageRouter languages,
                         io.github.vedmider.dylext.domain.port.out.SignalStore signals,
                         FreshnessGate freshness, io.github.vedmider.dylext.domain.port.out.Tokenizer tokenizer) {
        this.tokenizer = tokenizer;
        this.store = store;
        this.ledger = ledger;
        this.languages = languages;
        this.signals = signals;
        this.freshness = freshness;
    }

    @Override
    public Impact impactOf(String symbolId, int limit) {
        return impactOf(symbolId, limit, GraphReaders.global(store));
    }

    @Override
    public Impact impactOf(String symbolId, int limit, io.github.vedmider.dylext.domain.port.out.GraphReader graph) {
        Impact impact = compute(symbolId, limit, graph);
        if (impact.capabilityNote() == null) {   // a below-T2 note was never a served blast radius
            String served = String.join("\n", impact.callers()) + "\n" + String.join("\n", impact.tests());
            if (tokenizer == null) {
                ledger.recordServed(null, "impact_of", served, wholeFilesOf(impact));
            } else {
                ledger.recordServed(null, "impact_of", served, wholeFileTokens(impact));
            }
        }
        return impact;
    }

    @Override
    public List<String> typeOnlyCallers(String symbolId,
                                        io.github.vedmider.dylext.domain.port.out.GraphReader graphOrNull) {
        io.github.vedmider.dylext.domain.port.out.GraphReader graph = graphOrNull == null ? GraphReaders.global(store)
                : graphOrNull;
        String[] parts = symbolId.split(":", 3);
        List<String> ids = new java.util.ArrayList<>(List.of(symbolId));
        if (parts.length == 3) {
            graph.symbolIdsInFile(parts[0], parts[1]).stream().filter(id -> id.startsWith(symbolId + "#"))
                    .forEach(ids::add);
        }
        io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming in = graph.incoming(ids);
        java.util.Set<String> typeOnly = new java.util.LinkedHashSet<>();
        java.util.Set<String> other = new java.util.HashSet<>();
        for (String id : ids) {
            List<String> t = in.typeOnlyCallersOf(id);
            typeOnly.addAll(t);
            in.callersOf(id).stream().filter(c -> !t.contains(c)).forEach(other::add);
        }
        typeOnly.removeAll(other);   // a member call anywhere makes it a caller
        return List.copyOf(typeOnly);
    }

    @Override
    public List<String> ambiguousCallers(String symbolId,
                                         io.github.vedmider.dylext.domain.port.out.GraphReader graphOrNull) {
        io.github.vedmider.dylext.domain.port.out.GraphReader graph = graphOrNull == null ? GraphReaders.global(store)
                : graphOrNull;
        String[] parts = symbolId.split(":", 3);
        List<String> ids = new java.util.ArrayList<>(List.of(symbolId));
        if (parts.length == 3) {
            graph.symbolIdsInFile(parts[0], parts[1]).stream().filter(id -> id.startsWith(symbolId + "#"))
                    .forEach(ids::add);
        }
        io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming in = graph.incoming(ids);
        return ids.stream().flatMap(id -> in.ambiguousCallersOf(id).stream()).distinct().sorted().toList();
    }

    @Override
    public Impact workflowImpact(String symbolId, int limit,
                                 io.github.vedmider.dylext.domain.port.out.GraphReader graphOrNull) {
        return compute(symbolId, limit, graphOrNull == null ? GraphReaders.global(store) : graphOrNull);
    }

    private Impact compute(String symbolId, int limit, io.github.vedmider.dylext.domain.port.out.GraphReader graph) {
        freshness.ensureFresh(repoOf(symbolId));
        Symbol sym = store.findSymbol(symbolId).orElse(null);
        io.github.vedmider.dylext.domain.model.CapabilityTier tier =
                sym == null ? null : languages.tierOf(sym.language());
        if (tier != null && !tier.atLeast(io.github.vedmider.dylext.domain.model.CapabilityTier.T2_EDGES)) {
            String note = "impact_of needs call edges (" + io.github.vedmider.dylext.domain.model.CapabilityTier
                    .T2_EDGES.id() + "+); " + sym.language() + " is " + tier.id() + " (" + tier.describes() + ")";
            return new Impact(symbolId, List.of(), List.of(), false, note);
        }
        Impact impact = capToLimit(rankBySignal(sym != null && isAggregate(sym.kind())
                ? aggregate(symbolId, sym, graph)
                : new Impact(symbolId, graph.callersOf(symbolId).stream().sorted().toList(),
                        graph.testsFor(symbolId).stream().sorted().toList(), graph.hasAmbiguousCallers(symbolId))), limit);
        return impact;
    }

    @Override
    public boolean pendingReopen(String symbolId) {
        Symbol sym = store.findSymbol(symbolId).orElse(null);
        if (sym == null) {
            return store.hasPendingIncoming(symbolId);
        }
        if (!store.hasPendingReopen(sym.repo())) {
            return false;   // the common case: one cheap query instead of one per member
        }
        List<String> ids = new java.util.ArrayList<>(List.of(symbolId));
        if (isAggregate(sym.kind())) {
            store.symbolsInFile(sym.repo(), sym.filePath()).stream().map(Symbol::id)
                    .filter(m -> m.startsWith(symbolId + "#")).forEach(ids::add);
        }
        return store.anyPendingIncoming(ids);
    }

    @Override
    public String worstIncomingCertainty(String symbolId,
                                         io.github.vedmider.dylext.domain.port.out.GraphReader graphOrNull) {
        io.github.vedmider.dylext.domain.port.out.GraphReader graph =
                graphOrNull == null ? GraphReaders.global(store) : graphOrNull;
        Symbol sym = store.findSymbol(symbolId).orElse(null);
        java.util.List<String> ids = new java.util.ArrayList<>(List.of(symbolId));
        if (sym != null && isAggregate(sym.kind())) {
            graph.symbolIdsInFile(sym.repo(), sym.filePath()).stream()
                    .filter(m -> m.startsWith(symbolId + "#")).forEach(ids::add);
        }
        String worst = null;
        String worstType = null;
        io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming in = graph.incoming(ids);
        for (String id : ids) {
            boolean typeOnly = in.certaintyFromTypeRefsOnly(id);
            for (String c : in.certaintiesOf(id)) {
                if (typeOnly) {
                    worstType = io.github.vedmider.dylext.domain.analysis.RelationshipProjection.worst(worstType, c);
                } else {
                    worst = io.github.vedmider.dylext.domain.analysis.RelationshipProjection.worst(worst, c);
                }
            }
        }
        return worst != null ? worst : worstType;   // S5.28: type refs set the certainty only when nothing calls it
    }

    /** Callers and tests (rolled up over members for a type) read through {@code graph}; no side effects. */
    public Set<String> blastRadius(String symbolId, io.github.vedmider.dylext.domain.port.out.GraphReader graph) {
        Symbol sym = store.findSymbol(symbolId).orElse(null);
        Impact i = sym != null && isAggregate(sym.kind()) ? aggregate(symbolId, sym, graph)
                : new Impact(symbolId, graph.callersOf(symbolId), graph.testsFor(symbolId), false);
        Set<String> out = new LinkedHashSet<>(i.callers());
        out.addAll(i.tests());
        return out;
    }

    /** Keep only the top {@code limit} callers (after ranking) for big blast radii; flags truncation. */
    private Impact capToLimit(Impact impact, int limit) {
        if (limit <= 0 || impact.callers().size() <= limit) {
            return impact;
        }
        int total = impact.callers().size();
        List<String> kept = List.copyOf(impact.callers().subList(0, limit));
        List<ImpactUseCase.SignalRank> ranking = impact.signalRanking() == null ? null
                : List.copyOf(impact.signalRanking().subList(0, Math.min(limit, impact.signalRanking().size())));
        return new Impact(impact.symbolId(), kept, impact.tests(), impact.ambiguousOverload(),
                impact.capabilityNote(), ranking, true, total, impact.viaInterface());
    }

    /** Reorder callers by runtime-signal weight (hot & untested first) when signals exist; else unchanged. */
    private Impact rankBySignal(Impact base) {
        if (base.callers().isEmpty()) {
            return base;
        }
        var byId = signals.forSymbols(base.callers());
        if (byId.isEmpty()) {
            return base;   // no signals -> byte-identical to before
        }
        java.util.function.ToDoubleFunction<String> weight =
                id -> byId.containsKey(id) ? byId.get(id).weight() : 0.0;
        List<String> ordered = new java.util.ArrayList<>(base.callers());
        ordered.sort(java.util.Comparator.comparingDouble(weight).reversed());
        List<ImpactUseCase.SignalRank> ranking = ordered.stream()
                .map(id -> new ImpactUseCase.SignalRank(id, weight.applyAsDouble(id))).toList();
        return new Impact(base.symbolId(), ordered, base.tests(), base.ambiguousOverload(),
                base.capabilityNote(), ranking, false, 0, base.viaInterface());
    }

    /** Baseline an AI would pay without Dylext: reading each caller/test's file whole to find usages. */
    private String wholeFilesOf(Impact impact) {
        Set<String> ids = new LinkedHashSet<>();
        ids.addAll(impact.callers());
        ids.addAll(impact.tests());
        Set<String> seenFiles = new LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            store.findSymbol(id).ifPresent(s -> {
                if (seenFiles.add(s.repo() + "/" + s.filePath())) {
                    store.repoRoot(s.repo()).ifPresent(root ->
                            sb.append(readWhole(Path.of(root).resolve(s.filePath()))).append('\n'));
                }
            });
        }
        return sb.toString();
    }

    // S5.31 UC-G31.4: one batched symbol lookup per call; each file's tokens cached by mtime and size
    private int wholeFileTokens(Impact impact) {
        Set<String> ids = new LinkedHashSet<>(impact.callers());
        ids.addAll(impact.tests());
        if (ids.isEmpty()) {
            return 0;
        }
        java.util.Map<String, Path> roots = new java.util.HashMap<>();
        Set<Path> files = new LinkedHashSet<>();
        for (Symbol s : store.findSymbols(ids)) {
            Path root = roots.computeIfAbsent(s.repo(), r -> store.repoRoot(r).map(Path::of).orElse(null));
            if (root != null) {
                files.add(root.resolve(s.filePath()));
            }
        }
        int total = 0;
        for (Path f : files) {
            total += tokensOf(f);
        }
        return total;
    }

    private int tokensOf(Path file) {
        try {
            java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(file,
                    java.nio.file.attribute.BasicFileAttributes.class);
            long modified = a.lastModifiedTime().toMillis();
            FileTokens c = fileTokens.get(file);
            if (c != null && c.modified() == modified && c.size() == a.size()) {
                return c.tokens();
            }
            int t = tokenizer.count(Files.readString(file));
            fileTokens.put(file, new FileTokens(modified, a.size(), t));
            return t;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    private static String readWhole(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return "";
        }
    }

    /** A type has no direct call edges; roll its members' blast radius up, excluding internal members. */
    private Impact aggregate(String classId, Symbol sym, io.github.vedmider.dylext.domain.port.out.GraphReader graph) {
        String memberPrefix = classId + "#";
        List<String> ids = new java.util.ArrayList<>(List.of(classId));
        graph.symbolIdsInFile(sym.repo(), sym.filePath()).stream().filter(m -> m.startsWith(memberPrefix))
                .forEach(ids::add);
        io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming in = graph.incoming(ids);
        Set<String> callers = new LinkedHashSet<>();
        Set<String> tests = new LinkedHashSet<>();
        for (String id : ids) {
            callers.addAll(in.callersOf(id));
            tests.addAll(in.testsFor(id));
        }
        boolean ambiguous = ids.stream().anyMatch(in.ambiguous()::contains);
        callers.removeIf(id -> id.startsWith(memberPrefix) || id.equals(classId));
        return new Impact(classId, List.copyOf(callers), List.copyOf(tests), ambiguous)
                .withViaInterface(viaInterface(classId, ids, callers, tests, graph));
    }

    private static final int MAX_SUBTYPES_FOR_ATTRIBUTION = 3;

    /** Users of T's supertypes (and of their members T overrides) not already direct (specs/S2.13). */
    private List<String> viaInterface(String typeId, List<String> ownIds, Set<String> callers, Set<String> tests,
                                      io.github.vedmider.dylext.domain.port.out.GraphReader graph) {
        Set<String> ownSuffixes = new java.util.HashSet<>();
        ownIds.stream().filter(id -> id.startsWith(typeId + "#")).forEach(id -> ownSuffixes.add(id.substring(typeId.length())));
        List<String> targets = new java.util.ArrayList<>();
        Set<String> siblings = new java.util.HashSet<>();
        for (String s : graph.supertypesOf(typeId)) {
            List<String> subs = graph.subtypesOf(s);
            if (subs.size() > MAX_SUBTYPES_FOR_ATTRIBUTION) {
                continue;   // too generic to attribute its users to this one implementation
            }
            siblings.addAll(subs);
            targets.add(s);
            int c1 = s.indexOf(':');
            int c2 = s.indexOf(':', c1 + 1);
            graph.symbolIdsInFile(s.substring(0, c1), s.substring(c1 + 1, c2)).stream()
                    .filter(m -> m.startsWith(s + "#") && ownSuffixes.contains(m.substring(s.length())))
                    .forEach(targets::add);
        }
        if (targets.isEmpty()) {
            return List.of();
        }
        io.github.vedmider.dylext.domain.port.out.GraphReader.Incoming in = graph.incoming(targets);
        Set<String> via = new LinkedHashSet<>();
        for (String t : targets) {
            via.addAll(in.callersOf(t));
            via.addAll(in.testsFor(t));
        }
        via.removeAll(callers);
        via.removeAll(tests);
        via.removeAll(siblings);
        via.removeIf(id -> id.equals(typeId) || id.startsWith(typeId + "#")
                || targets.stream().anyMatch(t -> id.equals(t) || id.startsWith(t + "#")));
        return List.copyOf(via);
    }

    private static boolean isAggregate(SymbolKind kind) {
        return kind == SymbolKind.CLASS || kind == SymbolKind.INTERFACE
                || kind == SymbolKind.ENUM || kind == SymbolKind.RECORD;
    }

    private static String repoOf(String symbolId) {
        int i = symbolId == null ? -1 : symbolId.indexOf(':');
        return i > 0 ? symbolId.substring(0, i) : null;
    }
}
