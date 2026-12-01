package io.github.vedmider.dylext.domain.analysis;

import java.util.List;

/** Projects the stored {@code impact_certainty} dimension to the retired 3-value status (§18.B, specs/S2.8). */
public final class RelationshipProjection {

    private static final List<String> ORDER = List.of("direct", "potential", "speculative");

    private RelationshipProjection() {}

    public static String legacyStatus(String certainty) {
        return switch (check(certainty)) {
            case "direct" -> "Confirmed";
            case "potential" -> "Potential impact";
            default -> "Unknown";
        };
    }

    public static ImpactCertainty certainty(String certainty) {
        return switch (check(certainty)) {
            case "direct" -> ImpactCertainty.CONFIRMED;
            case "potential" -> ImpactCertainty.POTENTIAL_IMPACT;
            default -> ImpactCertainty.UNKNOWN;
        };
    }

    /** The less certain of two values; null means "no edge" and loses to any value. */
    public static String worst(String a, String b) {
        if (a == null) {
            return b == null ? null : check(b);
        }
        if (b == null) {
            return check(a);
        }
        return ORDER.indexOf(check(a)) >= ORDER.indexOf(check(b)) ? a : b;
    }

    private static String check(String certainty) {
        if (!ORDER.contains(certainty)) {
            throw new IllegalArgumentException("unknown impact_certainty: " + certainty);
        }
        return certainty;
    }
}
