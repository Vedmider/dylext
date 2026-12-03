package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonValue;

/** The kind of claim an {@link Evidence} row backs (§6). */
public enum EvidenceCategory {
    CALLER("caller"),
    CALLEE("callee"),
    TEST_REF("test_ref"),
    VIA_INTERFACE("via_interface"),
    TYPE_REF("type_ref"),
    TEST_EXEC("test_exec"),
    RUNTIME_COVERAGE("runtime_coverage"),
    RULE("rule"),
    DOC("doc"),
    DIAGNOSTIC("diagnostic"),
    DIFF_HUNK("diff_hunk");

    private final String wire;

    EvidenceCategory(String wire) {
        this.wire = wire;
    }

    @JsonValue
    public String wire() {
        return wire;
    }

    public static EvidenceCategory fromWire(String wire) {
        for (EvidenceCategory c : values()) {
            if (c.wire.equals(wire)) {
                return c;
            }
        }
        throw new IllegalArgumentException("unknown EvidenceCategory wire value: " + wire);
    }
}
