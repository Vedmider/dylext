package io.github.vedmider.dylext.domain.port.in;

import java.util.List;

/** Export of embeddable symbol texts and bulk verification of recalled ids (S4.11, ADR-09). */
public interface CodeCorpusUseCase {

    record Item(String symbolId, String text) {
    }

    record Page(String repo, String revision, String stalenessStatus, int total, int offset, List<Item> items) {
    }

    record Check(String symbolId, boolean exists, String kind, String signature, String path, Integer startLine,
                 Integer endLine) {
    }

    record Verified(String revision, String stalenessStatus, List<Check> symbols) {
    }

    Page corpus(String repo, int offset, int limit);

    Verified verify(List<String> symbolIds);
}
