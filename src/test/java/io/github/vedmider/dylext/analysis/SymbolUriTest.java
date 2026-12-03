package io.github.vedmider.dylext.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.29-identity-and-api-details.md (UC-G29.1), not from any implementation. */
class SymbolUriTest {

    @Test
    void reservedCharactersRoundTrip() {
        for (String id : new String[] {"r:a b#c.java:T#m(int)", "r:dir%20x/100%.py:f(x)", "r:q?.ts:x y%z",
                "r:ünï/cödé.go:Τ", "r:plain/A.java:A#m(String)"}) {
            assertEquals(id, SymbolUri.toId(SymbolUri.fromId(id)), id);
        }
    }

    @Test
    void reservedCharactersArePercentEncodedAndTheRestIsKept() {
        assertEquals("repo://r/a%20b%23c.java#T#m(int)", SymbolUri.fromId("r:a b#c.java:T#m(int)"));
        assertEquals("repo://r/100%25%3F.py#f%20g%25", SymbolUri.fromId("r:100%?.py:f g%"));
        assertEquals("repo://r/ünï.go#Τ", SymbolUri.fromId("r:ünï.go:Τ"));
    }

    @Test
    void parseDecodesThePathAndTheSymbolPath() {
        SymbolUri u = SymbolUri.parse("repo://r/a%20b%23c.java#T#m%20x");
        assertEquals("a b#c.java", u.path());
        assertEquals("T#m x", u.symbolPath());
    }
}
