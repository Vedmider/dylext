package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** specs/S5.35b UC-G35.2: outline, get_digest and search_symbols answer at the indexed HEAD only, and say so. */
class HeadOnlyRevisionFromSpecTest {

    private static final String HEAD = "4268f34c31384c2434244f9cdd893784ebb420dd";

    @Test
    void noRevisionHeadOrAPrefixOfTheIndexedHeadIsAccepted() {
        assertThatCode(() -> CodeToolHandler.headOnly("outline", null, HEAD)).doesNotThrowAnyException();
        assertThatCode(() -> CodeToolHandler.headOnly("outline", "HEAD", HEAD)).doesNotThrowAnyException();
        assertThatCode(() -> CodeToolHandler.headOnly("outline", "4268f34", HEAD)).doesNotThrowAnyException();
    }

    @Test
    void anotherRevisionIsRejectedNamingTheIndexedHead() {
        assertThatThrownBy(() -> CodeToolHandler.headOnly("get_digest", "a57ba47", HEAD))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("get_digest").hasMessageContaining("4268f34c").hasMessageContaining("HEAD");
        assertThatThrownBy(() -> CodeToolHandler.headOnly("outline", "42", HEAD)).as("too short to be a commit")
                .isInstanceOf(IllegalArgumentException.class);
    }
}
