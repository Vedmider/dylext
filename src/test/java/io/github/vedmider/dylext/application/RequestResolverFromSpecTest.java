package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase.RepoInfo;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Authored from specs/S1.0b-request-resolution.md, not from any implementation. */
class RequestResolverFromSpecTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";

    @TempDir
    Path tmp;

    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private final RetrieveUseCase retrieve = mock(RetrieveUseCase.class);
    private RequestResolver resolver;
    private Path outer;
    private Path inner;
    private Path elsewhere;

    @BeforeEach
    void setup() throws IOException {
        outer = Files.createDirectories(tmp.resolve("outer"));
        inner = Files.createDirectories(outer.resolve("modules/inner"));
        elsewhere = Files.createDirectories(tmp.resolve("elsewhere"));
        Files.createDirectories(outer.resolve("src/main"));
        when(catalog.listRepos()).thenReturn(List.of(
                new RepoInfo("outer", outer.toString(), "main", SHA, 1, 1),
                new RepoInfo("inner", inner.toString(), "main", SHA, 1, 1)));
        when(catalog.epochFor("outer")).thenReturn(EpochRef.committed("outer", SHA));
        resolver = new RequestResolver(catalog, retrieve);
    }

    private static void invalidScope(Throwable t) {
        assertThat(t).isInstanceOf(DylextToolException.class);
        assertThat(((DylextToolException) t).errorCode()).isEqualTo(ErrorCode.INVALID_SCOPE);
    }

    private static SymbolDigest sym(String id, String kind, String name) {
        return new SymbolDigest(id, kind, name, name + "()", "", 1, 2);
    }

    @Test
    void workspaceEqualToRootOrSubfolderResolvesToTheRepo() {
        assertThat(resolver.resolveRepo(null, outer.toString())).isEqualTo("outer");
        assertThat(resolver.resolveRepo(null, outer.resolve("src/main").toString())).isEqualTo("outer");
    }

    @Test
    void deepestContainingRootWinsForNestedRepos() {
        assertThat(resolver.resolveRepo(null, inner.toString())).isEqualTo("inner");
    }

    @Test
    void pathOutsideEveryRootIsInvalidScope() {
        assertThatThrownBy(() -> resolver.resolveRepo(null, elsewhere.toString())).satisfies(
                RequestResolverFromSpecTest::invalidScope);
    }

    @Test
    void relativeNulAndMissingPathsAreInvalidScope() {
        for (String bad : new String[] {"outer/src", outer + "/a\u0000b", outer.resolve("nope").toString()}) {
            assertThatThrownBy(() -> resolver.resolveRepo(null, bad)).satisfies(
                    RequestResolverFromSpecTest::invalidScope);
        }
    }

    @Test
    void textInsideButRealOutsideIsInvalidScope() {
        assertThatThrownBy(() -> resolver.resolveRepo(null, outer + "/../elsewhere")).satisfies(
                RequestResolverFromSpecTest::invalidScope);
    }

    @Test
    void symlinkEscapingTheRootIsRejectedAndInternalSymlinkAccepted() throws IOException {
        Path escape = Files.createSymbolicLink(outer.resolve("escape"), elsewhere);
        Path inside = Files.createSymbolicLink(outer.resolve("alias"), outer.resolve("src"));
        assertThatThrownBy(() -> resolver.resolveRepo(null, escape.toString())).satisfies(
                RequestResolverFromSpecTest::invalidScope);
        assertThat(resolver.resolveRepo(null, inside.toString())).isEqualTo("outer");
    }

    @Test
    void repoAndWorkspaceMustAgree() {
        assertThat(resolver.resolveRepo("outer", outer.toString())).isEqualTo("outer");
        assertThatThrownBy(() -> resolver.resolveRepo("inner", outer.toString())).satisfies(
                RequestResolverFromSpecTest::invalidScope);
    }

    @Test
    void neitherRepoNorWorkspaceIsRejected() {
        assertThatThrownBy(() -> resolver.resolveRepo(null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> resolver.resolveRepo(" ", " ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void uniqueNameResolvesAndUnknownNameIsInvalidScope() {
        when(retrieve.searchSymbols("outer", "Foo", 10)).thenReturn(List.of(sym("outer:a:Foo", "CLASS", "Foo"),
                sym("outer:b:Foobar", "CLASS", "Foobar")));
        assertThat(resolver.resolveSymbol("outer", null, "Foo")).isEqualTo("outer:a:Foo");
        when(retrieve.searchSymbols("outer", "Nope", 10)).thenReturn(List.of());
        assertThatThrownBy(() -> resolver.resolveSymbol("outer", null, "Nope")).satisfies(
                RequestResolverFromSpecTest::invalidScope);
    }

    @Test
    void ambiguousNameListsCandidates() {
        when(retrieve.searchSymbols("outer", "run", 10)).thenReturn(List.of(
                sym("outer:a:A#run()", "METHOD", "run"), sym("outer:b:B#run()", "METHOD", "run")));
        assertThatThrownBy(() -> resolver.resolveSymbol("outer", null, "run")).satisfies(t -> {
            invalidScope(t);
            assertThat(t.getMessage()).contains("outer:a:A#run()").contains("outer:b:B#run()");
        });
    }

    @Test
    void twoSameNamedTypesAreListedBeforeTheirConstructors() {
        List<SymbolDigest> hits = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            hits.add(sym("outer:t:T#T(" + i + ")", "CONSTRUCTOR", "T"));
        }
        hits.add(sym("outer:a:a.T", "CLASS", "T"));
        hits.add(sym("outer:b:b.T", "CLASS", "T"));
        when(retrieve.searchSymbols("outer", "T", 10)).thenReturn(hits);
        assertThatThrownBy(() -> resolver.resolveSymbol("outer", null, "T"))
                .hasMessageContaining("outer:a:a.T").hasMessageContaining("outer:b:b.T");
    }

    @Test
    void aCandidateIdPassedBackAsSymbolIsAcceptedAsSymbolId() {
        assertThat(resolver.resolveSymbol("outer", null, "outer:a:A#run()")).isEqualTo("outer:a:A#run()");
        var digests = org.mockito.Mockito.mock(io.github.vedmider.dylext.domain.port.out.DigestStore.class);
        when(digests.idForUri("repo://outer/a#A.run()")).thenReturn(java.util.Optional.of("outer:a:A#run()"));
        assertThat(new RequestResolver(catalog, retrieve, digests).resolveSymbol("outer", null, "repo://outer/a#A.run()"))
                .isEqualTo("outer:a:A#run()");
        verify(retrieve, never()).searchSymbols(anyString(), anyString(), anyInt());
    }

    @Test
    void aTypeWinsOverItsOwnConstructor() {
        when(retrieve.searchSymbols("outer", "Svc", 10)).thenReturn(List.of(
                sym("outer:s:Svc", "CLASS", "Svc"), sym("outer:s:Svc#Svc()", "CONSTRUCTOR", "Svc")));
        assertThat(resolver.resolveSymbol("outer", null, "Svc")).isEqualTo("outer:s:Svc");
    }

    @Test
    void explicitSymbolIdIsReturnedWithoutSearching() {
        assertThat(resolver.resolveSymbol("outer", "outer:x:X", "ignored")).isEqualTo("outer:x:X");
        verify(retrieve, never()).searchSymbols(anyString(), anyString(), anyInt());
    }

    @Test
    void revisionAcceptsHeadFullShaAndSevenCharPrefixOnly() {
        for (String ok : new String[] {null, "", "HEAD", "head", SHA, SHA.substring(0, 7)}) {
            assertThatCode(() -> resolver.checkRevision("outer", ok)).doesNotThrowAnyException();
        }
        for (String bad : new String[] {"main", "deadbeef", SHA.substring(0, 6)}) {
            assertThatThrownBy(() -> resolver.checkRevision("outer", bad)).satisfies(
                    RequestResolverFromSpecTest::invalidScope);
        }
    }

    @Test
    void unknownSymbolNamesAnUnreachableParserInsteadOfReadingAsAbsent() {
        when(retrieve.searchSymbols(anyString(), anyString(), anyInt())).thenReturn(List.of());
        when(catalog.languages()).thenReturn(List.of(
                new RepoCatalogUseCase.LanguageInfo("python", List.of(".py"), false, "http://x (unreachable)", "REMOTE"),
                new RepoCatalogUseCase.LanguageInfo("java", List.of(".java"), true, "built-in", "BUILTIN")));
        assertThatThrownBy(() -> resolver.resolveSymbol("outer", null, "pyfunc"))
                .hasMessageContaining("parser unreachable").hasMessageContaining("python")
                .satisfies(RequestResolverFromSpecTest::invalidScope);
    }

    @Test
    void unknownSymbolWithAllParsersHealthyHasNoParserHint() {
        when(retrieve.searchSymbols(anyString(), anyString(), anyInt())).thenReturn(List.of());
        when(catalog.languages()).thenReturn(List.of(
                new RepoCatalogUseCase.LanguageInfo("java", List.of(".java"), true, "built-in", "BUILTIN")));
        assertThatThrownBy(() -> resolver.resolveSymbol("outer", null, "nope"))
                .hasMessageNotContaining("parser");
    }

    @Test
    void aNulByteAtTheStartOfTheWorkspacePathIsRejected() {
        assertThatThrownBy(() -> resolver.resolveRepo(null, "\0" + outer)).satisfies(
                RequestResolverFromSpecTest::invalidScope).hasMessageContaining("NUL byte");
    }
}
