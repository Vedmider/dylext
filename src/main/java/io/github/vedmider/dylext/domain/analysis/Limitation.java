package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonValue;

/** Explicit honesty disclosures attached to an analysis response (§16.A, INV-03). */
public enum Limitation {
    UNRESOLVED_DYNAMIC_EDGES("unresolved_dynamic_edges"),
    SESTACON_UNAVAILABLE("sestacon_unavailable"),
    STALENESS_UNVERIFIED("staleness_unverified"),
    EXTENDED_ANALYZER_TIMEOUT("extended_analyzer_timeout"),
    INDEX_BUILDING("index_building"),
    INDEX_PARTIAL("index_partial"),
    REVISION_SUPERSEDED("revision_superseded"),
    METADATA_HEAVY("metadata_heavy"),
    PARSER_UNREACHABLE("parser_unreachable"),
    RULES_UNAVAILABLE("rules_unavailable"),
    SEMANTIC_UNAVAILABLE("semantic_unavailable"),
    SEMANTIC_PARTIAL("semantic_partial"),
    BRANCH_NOT_INDEXED("branch_not_indexed");

    private final String wire;

    Limitation(String wire) {
        this.wire = wire;
    }

    @JsonValue
    public String wire() {
        return wire;
    }

    public static Limitation fromWire(String wire) {
        for (Limitation l : values()) {
            if (l.wire.equals(wire)) {
                return l;
            }
        }
        throw new IllegalArgumentException("unknown Limitation wire value: " + wire);
    }
}
