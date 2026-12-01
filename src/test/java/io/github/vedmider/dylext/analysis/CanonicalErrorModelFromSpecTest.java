package io.github.vedmider.dylext.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.scope.InvalidScopeException;
import io.github.vedmider.dylext.domain.scope.RepoPathScopeGuard;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.1b-canonical-error-model.md, not from any implementation. */
class CanonicalErrorModelFromSpecTest {

    @Test
    void theFiveCanonicalCodesHaveTheirExactWireStrings() {
        assertEquals("INVALID_SCOPE", ErrorCode.INVALID_SCOPE.wire());
        assertEquals("INDEX_NOT_READY", ErrorCode.INDEX_NOT_READY.wire());
        assertEquals("ANALYSIS_EXPIRED", ErrorCode.ANALYSIS_EXPIRED.wire());
        assertEquals("BUDGET_EXCEEDED", ErrorCode.BUDGET_EXCEEDED.wire());
        assertEquals("INTERNAL_ERROR", ErrorCode.INTERNAL_ERROR.wire());
    }

    @Test
    void everyCodeHasANonBlankRecoveryHint() {
        for (ErrorCode c : ErrorCode.values()) {
            assertFalse(c.recoveryHint().isBlank(), c.name());
        }
    }

    @Test
    void wireRoundTrips() {
        for (ErrorCode c : ErrorCode.values()) {
            assertEquals(c, ErrorCode.fromWire(c.wire()));
        }
    }

    @Test
    void unknownWireCodeIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ErrorCode.fromWire("nope"));
    }

    @Test
    void exceptionCarriesCodeAndEnum() {
        DylextToolException e = new DylextToolException(ErrorCode.BUDGET_EXCEEDED, "msg");
        assertEquals("BUDGET_EXCEEDED", e.code());
        assertEquals(ErrorCode.BUDGET_EXCEEDED, e.errorCode());
    }

    @Test
    void nullCodeIsRejected() {
        assertThrows(NullPointerException.class, () -> new DylextToolException(null, "msg"));
    }

    @Test
    void scopeGuardRejectionIsTheSharedTypeWithInvalidScope() {
        DylextToolException e = assertThrows(InvalidScopeException.class,
                () -> RepoPathScopeGuard.canonicalize("/etc/passwd"));
        assertInstanceOf(DylextToolException.class, e);
        assertEquals(ErrorCode.INVALID_SCOPE, e.errorCode());
    }
}
