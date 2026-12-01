package io.github.vedmider.dylext.scope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.vedmider.dylext.domain.scope.InvalidScopeException;
import io.github.vedmider.dylext.domain.scope.RepoPathScopeGuard;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.0-repo-path-scope-guard.md, not from any implementation. */
class RepoPathScopeGuardFromSpecTest {

    private static InvalidScopeException rejected(String path) {
        return assertThrows(InvalidScopeException.class, () -> RepoPathScopeGuard.canonicalize(path));
    }

    @Test
    void nullIsOutOfScope() {
        rejected(null);
    }

    @Test
    void emptyIsOutOfScope() {
        rejected("");
    }

    @Test
    void blankIsOutOfScope() {
        rejected("   ");
    }

    @Test
    void absolutePathIsOutOfScope() {
        rejected("/etc/passwd");
    }

    @Test
    void traversalSegmentIsOutOfScope() {
        rejected("src/../etc");
    }

    @Test
    void bareParentIsOutOfScope() {
        rejected("..");
    }

    @Test
    void leadingParentIsOutOfScope() {
        rejected("../outside");
    }

    @Test
    void backslashSeparatorIsOutOfScope() {
        rejected("src\\win");
    }

    @Test
    void embeddedNulIsOutOfScope() {
        rejected("a/b\u0000c");
    }

    @Test
    void pathNormalizingToNothingIsOutOfScope() {
        rejected(".");
    }

    @Test
    void cleanNestedPathIsReturnedUnchanged() {
        assertEquals("src/main/App.java", RepoPathScopeGuard.canonicalize("src/main/App.java"));
    }

    @Test
    void leadingDotSlashIsNormalizedAway() {
        assertEquals("src/main/App.java", RepoPathScopeGuard.canonicalize("./src/main/App.java"));
    }

    @Test
    void duplicateSlashAndInteriorDotAreCollapsed() {
        assertEquals("src/main/App.java", RepoPathScopeGuard.canonicalize("src//main/./App.java"));
    }

    @Test
    void trailingSlashIsStripped() {
        assertEquals("src/main/App.java", RepoPathScopeGuard.canonicalize("src/main/App.java/"));
    }

    @Test
    void rejectionCarriesTheInvalidScopeCode() {
        assertEquals("INVALID_SCOPE", rejected("/etc/passwd").code());
    }

    @Test
    void canonicalizationIsIdempotent() {
        String once = RepoPathScopeGuard.canonicalize("./src//main/App.java/");
        assertEquals(once, RepoPathScopeGuard.canonicalize(once));
    }
}
