package io.github.vedmider.dylext.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.scope.InvalidScopeException;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.4-symbol-uri-shim.md, not from any implementation. */
class SymbolUriFromSpecTest {

    @Test
    void methodIdMapsToCanonicalUri() {
        assertEquals("repo://dylext/src/A.java#A#m(String)",
                SymbolUri.fromId("dylext:src/A.java:A#m(String)"));
    }

    @Test
    void roundTripHoldsForMethodOverloadAndModule() {
        for (String id : new String[] {"dylext:src/A.java:A#m(String)",
                "dylext:src/A.java:A#m(String,int)", "dylext:src/A.java:<module>"}) {
            assertEquals(id, SymbolUri.toId(SymbolUri.fromId(id)));
        }
    }

    @Test
    void symbolPathWithColonIsPreserved() {
        String id = "r:a/b.ts:ns:fn(x)";
        assertEquals(id, SymbolUri.toId(SymbolUri.fromId(id)));
    }

    @Test
    void pathIsCanonicalized() {
        assertEquals("repo://dylext/src/A.java#A", SymbolUri.fromId("dylext:./src//A.java:A"));
    }

    @Test
    void traversalPathIsInvalidScope() {
        assertThrows(InvalidScopeException.class, () -> SymbolUri.fromId("dylext:../x:A"));
    }

    @Test
    void malformedIdsAreRejected() {
        for (String bad : new String[] {null, "", "nocolons", "r:p", ":p:s", "r::s", "r:p:"}) {
            assertThrows(IllegalArgumentException.class, () -> SymbolUri.fromId(bad), String.valueOf(bad));
        }
    }

    @Test
    void parseSplitsRepoPathAndSymbolPath() {
        SymbolUri u = SymbolUri.parse("repo://dylext/src/A.java#A#m()");
        assertEquals("dylext", u.repo());
        assertEquals("src/A.java", u.path());
        assertEquals("A#m()", u.symbolPath());
    }

    @Test
    void parseRejectsForeignScheme() {
        assertThrows(IllegalArgumentException.class, () -> SymbolUri.parse("http://x/y#z"));
    }
}
