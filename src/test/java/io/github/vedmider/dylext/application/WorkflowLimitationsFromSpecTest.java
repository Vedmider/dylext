package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.19 (parser_unreachable) and S1.20 (staleness_unverified). */
class WorkflowLimitationsFromSpecTest {

    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);

    @Test
    void aStaleRepoAndSkippedLanguagesAreBothDisclosedOnce() {
        when(catalog.stale("r")).thenReturn(true);
        when(catalog.unreachableLanguages("r")).thenReturn(Set.of("python"));
        assertThat(ExplainSymbolService.withParserUnreachable(List.of(Limitation.INDEX_PARTIAL), catalog, "r"))
                .containsExactly(Limitation.INDEX_PARTIAL, Limitation.PARSER_UNREACHABLE, Limitation.STALENESS_UNVERIFIED);
        assertThat(ExplainSymbolService.withParserUnreachable(List.of(Limitation.STALENESS_UNVERIFIED), catalog, "r"))
                .containsExactly(Limitation.STALENESS_UNVERIFIED, Limitation.PARSER_UNREACHABLE);
    }

    @Test
    void aFreshFullyParsedRepoAddsNothing() {
        List<Limitation> base = List.of();
        assertThat(ExplainSymbolService.withParserUnreachable(base, catalog, "r")).isSameAs(base);
    }
}
