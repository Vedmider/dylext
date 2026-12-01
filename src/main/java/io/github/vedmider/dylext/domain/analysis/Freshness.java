package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonValue;

/** How trustworthy an evidence item's revision binding is (§6, INV-03). */
public enum Freshness {
    VERIFIED("verified"),
    POTENTIALLY_STALE("potentially_stale"),
    UNVERIFIED("unverified");

    private final String wire;

    Freshness(String wire) {
        this.wire = wire;
    }

    @JsonValue
    public String wire() {
        return wire;
    }

    public static Freshness fromWire(String wire) {
        for (Freshness f : values()) {
            if (f.wire.equals(wire)) {
                return f;
            }
        }
        throw new IllegalArgumentException("unknown Freshness wire value: " + wire);
    }
}
