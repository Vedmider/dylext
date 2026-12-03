package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Token-cheap evidence row: id, category, simple symbol, path:lines, first signature line (§16.A); {@code cert} only
 * when not confirmed (S5.29), {@code d} only when the distance is above 1 (S5.36).
 */
public record CompactEvidence(String id, String cat, String sym, String at,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String sig,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String cert,
                              @JsonInclude(JsonInclude.Include.NON_NULL) Integer d) {

    public CompactEvidence(String id, String cat, String sym, String at, String sig) {
        this(id, cat, sym, at, sig, null, null);
    }

    public CompactEvidence(String id, String cat, String sym, String at, String sig, String cert) {
        this(id, cat, sym, at, sig, cert, null);
    }
}
