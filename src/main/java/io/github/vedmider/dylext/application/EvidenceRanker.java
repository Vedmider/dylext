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
            .thenComparingInt(RankItem::tokenCost);

    private EvidenceRanker() {}

    static List<RankItem> rank(List<RankItem> items) {
        return items.stream().sorted(ORDER).toList();
    }
}
