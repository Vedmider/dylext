package io.github.vedmider.dylext.specdemo;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Worked example for S0.0 — authored from specs/S0.0-example.md, not from any
 * implementation. The guard is implemented inline so the scaffolding compiles and
 * runs with zero production code; it demonstrates the spec->spec-test loop.
 */
class SpecScaffoldingDemoFromSpecTest {

    // Behavior under test, specified by specs/S0.0-example.md.
    private static boolean isSafeRepoRelativePath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        if (path.startsWith("/") || path.contains("\\")) {
            return false;
        }
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    @Test
    void nullIsRejected() {
        assertFalse(isSafeRepoRelativePath(null));
    }

    @Test
    void emptyIsRejected() {
        assertFalse(isSafeRepoRelativePath(""));
    }

    @Test
    void absolutePathIsRejected() {
        assertFalse(isSafeRepoRelativePath("/etc/passwd"));
    }

    @Test
    void parentTraversalSegmentIsRejected() {
        assertFalse(isSafeRepoRelativePath("src/../etc"));
    }

    @Test
    void backslashSeparatorIsRejected() {
        assertFalse(isSafeRepoRelativePath("src\\win"));
    }

    @Test
    void cleanNestedPathIsAccepted() {
        assertTrue(isSafeRepoRelativePath("src/main/App.java"));
    }
}
