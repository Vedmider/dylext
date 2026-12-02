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
        java.util.Map<String, Double> weight = new java.util.HashMap<>();
        if (im.signalRanking() != null) {
            im.signalRanking().forEach(r -> weight.put(
                    io.github.vedmider.dylext.domain.analysis.SymbolUri.fromId(r.id()), r.weight()));
        }
        io.github.vedmider.dylext.domain.analysis.ImpactCertainty certainty = im.ambiguousOverload()
                ? io.github.vedmider.dylext.domain.analysis.ImpactCertainty.POTENTIAL_IMPACT
                : io.github.vedmider.dylext.domain.analysis.ImpactCertainty.CONFIRMED;
        java.util.Map<String, io.github.vedmider.dylext.domain.analysis.Evidence> byUri = new java.util.LinkedHashMap<>();
        drafts.forEach(d -> byUri.putIfAbsent(d.subjectUri(), d));
        List<RankItem> items = drafts.stream().map(d -> new RankItem(d.subjectUri(), 1, certainty,
                weight.getOrDefault(d.subjectUri(), 0.0), d.tokenCost())).toList();
        return rank(items).stream().map(i -> byUri.get(i.id())).toList();
    }

    static List<RankItem> rank(List<RankItem> items) {
        return items.stream().sorted(ORDER).toList();
    }
}
