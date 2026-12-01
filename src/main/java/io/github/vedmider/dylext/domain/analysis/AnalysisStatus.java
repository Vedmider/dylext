package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonValue;

/** Top-level outcome of an analysis response envelope (§16.A). */
public enum AnalysisStatus {
    COMPLETE("complete"),
    PARTIAL("partial"),
    BUILDING("building"),
    FAILED("failed");

    private final String wire;

    AnalysisStatus(String wire) {
        this.wire = wire;
    }

    @JsonValue
    public String wire() {
        return wire;
    }

    public static AnalysisStatus fromWire(String wire) {
        for (AnalysisStatus s : values()) {
            if (s.wire.equals(wire)) {
                return s;
            }
        }
        throw new IllegalArgumentException("unknown AnalysisStatus wire value: " + wire);
    }
}
