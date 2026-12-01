package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonValue;

/** How certain an impacted item is (§18.B projection of the relationship resolution status). */
public enum ImpactCertainty {
    CONFIRMED("confirmed"),
    POTENTIAL_IMPACT("potential_impact"),
    UNKNOWN("unknown");

    private final String wire;

    ImpactCertainty(String wire) {
        this.wire = wire;
    }

    @JsonValue
    public String wire() {
        return wire;
    }

    public static ImpactCertainty fromWire(String wire) {
        for (ImpactCertainty c : values()) {
            if (c.wire.equals(wire)) {
                return c;
            }
        }
        throw new IllegalArgumentException("unknown ImpactCertainty wire value: " + wire);
    }
}
