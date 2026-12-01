package io.github.vedmider.dylext.domain.analysis;

/** One rankable impacted item with the signals the ranker orders by (ADR-03). */
public record RankItem(String id, int distance, ImpactCertainty certainty, double signalWeight, int tokenCost) {
}
