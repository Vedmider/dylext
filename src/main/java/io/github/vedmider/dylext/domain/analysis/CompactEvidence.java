package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Token-cheap evidence row: id, category, simple symbol, path:lines, first signature line (§16.A). */
public record CompactEvidence(String id, String cat, String sym, String at,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String sig) {
}
