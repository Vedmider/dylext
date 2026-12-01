package io.github.vedmider.dylext.domain.analysis;

/** Richness of evidence rows in a response (§16.A): compact by default, full on request. */
public enum Verbosity {
    COMPACT, FULL;

    public static Verbosity fromWire(String wire) {
        if (wire == null || wire.isBlank()) {
            return COMPACT;
        }
        for (Verbosity v : values()) {
            if (v.name().equalsIgnoreCase(wire)) {
                return v;
            }
        }
        throw new IllegalArgumentException("unknown verbosity (compact|full): " + wire);
    }
}
