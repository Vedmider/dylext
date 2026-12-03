package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.RankItem;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Lexicographic, stable ranking: distance, confidence, test-gap (signal weight), token cost (ADR-03). */
final class EvidenceRanker {

    private static final Comparator<RankItem> ORDER = Comparator
            .comparingInt(RankItem::distance)
            .thenComparing(RankItem::certainty)
            .thenComparing(Comparator.comparingDouble(RankItem::signalWeight).reversed())
            .thenComparingInt(RankItem::tokenCost)
            .thenComparing(RankItem::id);   // S3.2: ties never depend on the store's text collation

    private static final List<EvidenceCategory> CATEGORY_ORDER = List.of(EvidenceCategory.CALLER,
            EvidenceCategory.TEST_REF, EvidenceCategory.TYPE_REF, EvidenceCategory.VIA_INTERFACE);

    private EvidenceRanker() {}

    /** Re-orders evidence drafts of one category by the impact's signal weights (ADR-03). */
    static List<Evidence> rankDrafts(List<Evidence> drafts, Impact im) {
        return rankDrafts(drafts, im, null);
    }

    /** S5.26: with the fan-out callers known, only those rows are potential; precisely bound rows rank first. */
    static List<Evidence> rankDrafts(List<Evidence> drafts, Impact im, Set<String> ambiguousIds) {
        Map<String, Double> weight = new HashMap<>();
        if (im.signalRanking() != null) {
            im.signalRanking().forEach(r -> weight.put(SymbolUri.fromId(r.id()), r.weight()));
        }
        Set<String> fanOut = ambiguousIds == null ? null
                : ambiguousIds.stream().map(SymbolUri::fromId).collect(Collectors.toSet());
        ImpactCertainty certainty = im.ambiguousOverload() ? ImpactCertainty.POTENTIAL_IMPACT : ImpactCertainty.CONFIRMED;
        Map<String, Evidence> byUri = new LinkedHashMap<>();
        drafts.forEach(d -> byUri.putIfAbsent(d.subjectUri(), d));
        List<RankItem> items = drafts.stream().map(d -> new RankItem(d.subjectUri(), d.distance(),
                d.distance() > 1 ? ImpactCertainty.POTENTIAL_IMPACT
                        : fanOut == null ? certainty
                        : fanOut.contains(d.subjectUri()) ? ImpactCertainty.POTENTIAL_IMPACT : ImpactCertainty.CONFIRMED,
                weight.getOrDefault(d.subjectUri(), 0.0), d.tokenCost())).toList();
        return rank(items).stream().map(i -> byUri.get(i.id()).withCertainty(itemCertainty(byUri.get(i.id()), i)))
                .toList();
    }

    /** UC-G29.4: type references and interface users are potential by kind; a call row keeps its ranked certainty. */
    private static ImpactCertainty itemCertainty(Evidence e, RankItem i) {
        return switch (e.category()) {
            case TYPE_REF, VIA_INTERFACE -> ImpactCertainty.POTENTIAL_IMPACT;
            default -> i.certainty();
        };
    }

    /** S5.36: one order across categories - certainty, distance, category, then the order inside the category. */
    static List<Evidence> globalOrder(List<Evidence> rows) {
        Map<Evidence, Integer> position = new IdentityHashMap<>();
        rows.forEach(e -> position.put(e, position.size()));
        return rows.stream().sorted(Comparator
                .comparing((Evidence e) -> e.certainty() == null ? ImpactCertainty.CONFIRMED : e.certainty())
                .thenComparingInt(Evidence::distance)
                .thenComparingInt(e -> categoryRank(e.category()))
                .thenComparingInt(position::get)).toList();
    }

    private static int categoryRank(EvidenceCategory c) {
        int i = CATEGORY_ORDER.indexOf(c);
        return i < 0 ? CATEGORY_ORDER.size() : i;
    }

    static List<RankItem> rank(List<RankItem> items) {
        List<RankItem> sorted = items.stream().sorted(ORDER).toList();
        // F-061: within one distance+certainty band, every file's first row before any file's second row
        Map<String, Integer> ordinal = new HashMap<>();
        Map<RankItem, Integer> fileRank = new IdentityHashMap<>();
        Map<RankItem, Integer> position = new IdentityHashMap<>();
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
