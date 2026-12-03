package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Token-cheap evidence row: id, category, simple symbol, path:lines, first signature line (§16.A); {@code cert} only when not confirmed (S5.29). */
public record CompactEvidence(String id, String cat, String sym, String at,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String sig,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String cert) {

    public CompactEvidence(String id, String cat, String sym, String at, String sig) {
        this(id, cat, sym, at, sig, null);
    }
}
