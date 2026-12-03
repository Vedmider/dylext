package io.github.vedmider.dylext.domain.port.in;

import java.util.List;

/** {@code search_symbols mode=semantic|hybrid} (specs/S5.11c). */
public interface SemanticSearchUseCase {

    record Hit(String id, String kind, String name, String signature, String docFirstLine, int startLine, int endLine,
               double score) {
    }

    record Result(String mode, List<Hit> hits, List<String> limitations, int embedded, int total) {
    }

    Result search(String repo, String query, int topK, String pathPrefix, String mode);

    /** Hybrid targets for a workflow tool: the lexical half is not recorded to the ledger (specs/S5.11d). */
    Result targets(String repo, String query, int topK);
}
