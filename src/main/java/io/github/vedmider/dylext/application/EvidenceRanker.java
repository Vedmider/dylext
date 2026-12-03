package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.RankItem;
import java.util.Comparator;
import java.util.List;

/** Lexicographic, stable ranking: distance, confidence, test-gap (signal weight), token cost (ADR-03). */
final class EvidenceRanker {

    private static final Comparator<RankItem> ORDER = Comparator
            .comparingInt(RankItem::distance)
            .thenComparing(RankItem::certainty)
            .thenComparing(Comparator.comparingDouble(RankItem::signalWeight).reversed())
            .thenComparingInt(RankItem::tokenCost)
            .thenComparing(RankItem::id);   // S3.2: ties never depend on the store's text collation

    private EvidenceRanker() {}

    /** Re-orders evidence drafts of one category by the impact's signal weights (ADR-03). */
    static List<io.github.vedmider.dylext.domain.analysis.Evidence> rankDrafts(
            List<io.github.vedmider.dylext.domain.analysis.Evidence> drafts,
            io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact im) {
        return rankDrafts(drafts, im, null);
    }

    /** S5.26: with the fan-out callers known, only those rows are potential; precisely bound rows rank first. */
    static List<io.github.vedmider.dylext.domain.analysis.Evidence> rankDrafts(
            List<io.github.vedmider.dylext.domain.analysis.Evidence> drafts,
            io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact im, java.util.Set<String> ambiguousIds) {
        java.util.Map<String, Double> weight = new java.util.HashMap<>();
        if (im.signalRanking() != null) {
            im.signalRanking().forEach(r -> weight.put(
                    io.github.vedmider.dylext.domain.analysis.SymbolUri.fromId(r.id()), r.weight()));
        }
        java.util.Set<String> fanOut = ambiguousIds == null ? null : ambiguousIds.stream()
                .map(io.github.vedmider.dylext.domain.analysis.SymbolUri::fromId)
                .collect(java.util.stream.Collectors.toSet());
        io.github.vedmider.dylext.domain.analysis.ImpactCertainty certainty = im.ambiguousOverload()
                ? io.github.vedmider.dylext.domain.analysis.ImpactCertainty.POTENTIAL_IMPACT
                : io.github.vedmider.dylext.domain.analysis.ImpactCertainty.CONFIRMED;
        java.util.Map<String, io.github.vedmider.dylext.domain.analysis.Evidence> byUri = new java.util.LinkedHashMap<>();
        drafts.forEach(d -> byUri.putIfAbsent(d.subjectUri(), d));
        List<RankItem> items = drafts.stream().map(d -> new RankItem(d.subjectUri(), 1,
                fanOut == null ? certainty : fanOut.contains(d.subjectUri())
                        ? io.github.vedmider.dylext.domain.analysis.ImpactCertainty.POTENTIAL_IMPACT
                        : io.github.vedmider.dylext.domain.analysis.ImpactCertainty.CONFIRMED,
                weight.getOrDefault(d.subjectUri(), 0.0), d.tokenCost())).toList();
        return rank(items).stream().map(i -> byUri.get(i.id()).withCertainty(itemCertainty(byUri.get(i.id()), i)))
                .toList();
    }

    /** UC-G29.4: type references and interface users are potential by kind; a call row keeps its ranked certainty. */
    private static io.github.vedmider.dylext.domain.analysis.ImpactCertainty itemCertainty(
            io.github.vedmider.dylext.domain.analysis.Evidence e, RankItem i) {
        return switch (e.category()) {
            case TYPE_REF, VIA_INTERFACE -> io.github.vedmider.dylext.domain.analysis.ImpactCertainty.POTENTIAL_IMPACT;
            default -> i.certainty();
        };
    }

    static List<RankItem> rank(List<RankItem> items) {
        List<RankItem> sorted = items.stream().sorted(ORDER).toList();
        // F-061: within one distance+certainty band, every file's first row before any file's second row
        java.util.Map<String, Integer> ordinal = new java.util.HashMap<>();
        java.util.Map<RankItem, Integer> fileRank = new java.util.IdentityHashMap<>();
        java.util.Map<RankItem, Integer> position = new java.util.IdentityHashMap<>();
        for (RankItem i : sorted) {
            fileRank.put(i, ordinal.merge(i.distance() + "|" + i.certainty() + "|" + fileOf(i.id()), 1, Integer::sum));
            position.put(i, position.size());
        }
        return sorted.stream().sorted(Comparator.comparingInt(RankItem::distance).thenComparing(RankItem::certainty)
                .thenComparingInt(fileRank::get).thenComparingInt(position::get)).toList();
    }

    private static String fileOf(String uri) {
        int hash = uri == null ? -1 : uri.indexOf('#');
        return hash < 0 ? String.valueOf(uri) : uri.substring(0, hash);
    }
}
