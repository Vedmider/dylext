package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.SharedPostgresTestBase;

import io.github.vedmider.dylext.domain.model.CodeEdge;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Summary;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class PgDigestStoreIT extends SharedPostgresTestBase {


    @Autowired
    private DigestStore store;

    private static Symbol symbol(String path, String hash) {
        String id = Symbol.idOf("demo", "A.java", path);
        return new Symbol(id, "demo", "A.java", "java", SymbolKind.METHOD, "m", path,
                "void m()", "does a thing", 10, 20, List.of("B.other"), hash);
    }

    private static Symbol named(String name) {
        return new Symbol(Symbol.idOf("demo", "A.java", "A#" + name), "demo", "A.java", "java", SymbolKind.METHOD, name,
                "A#" + name, "void " + name + "()", "", 1, 2, List.of(), "h");
    }

    @Test
    void searchMatchesUnderscorePercentAndBackslashLiterally() {
        for (String n : List.of("percent_one", "percentXone", "pct%sign", "pctXsign", "back\\slash")) {
            store.upsert(named(n), new Skeleton(named(n).id(), "h", n, 1));
        }

        assertThat(store.searchSymbols("demo", "percent_one", 10, null)).extracting(Symbol::name)
                .containsExactly("percent_one");
        assertThat(store.searchSymbols("demo", "pct%sign", 10, null)).extracting(Symbol::name)
                .containsExactly("pct%sign");
        assertThat(store.searchSymbols("demo", "k\\s", 10, null)).extracting(Symbol::name)
                .containsExactly("back\\slash");
    }

    @Test
    void upsertThenReadBackSymbolAndSkeleton() {
        Symbol s = symbol("A.m", "h1");
        store.upsert(s, new Skeleton(s.id(), "h1", "void m()", 3));

        assertThat(store.findSymbol(s.id())).get()
                .satisfies(r -> {
                    assertThat(r.name()).isEqualTo("m");
                    assertThat(r.startLine()).isEqualTo(10);
                    assertThat(r.endLine()).isEqualTo(20);
                });
        assertThat(store.findSkeleton(s.id())).get()
                .satisfies(r -> assertThat(r.text()).isEqualTo("void m()"));
    }

    @Test
    void upsertIsIdempotentAndUpdatesInPlace() {
        Symbol s = symbol("A.upd", "h1");
        store.upsert(s, new Skeleton(s.id(), "h1", "old", 1));
        store.upsert(s, new Skeleton(s.id(), "h2", "new", 2));

        assertThat(store.findSkeleton(s.id())).get()
                .satisfies(r -> {
                    assertThat(r.text()).isEqualTo("new");
                    assertThat(r.contentHash()).isEqualTo("h2");
                });
    }

    @Test
    void symbolsInFileAreOrderedByStartLine() {
        store.upsert(symbol("A.late", "h"), new Skeleton(Symbol.idOf("demo", "A.java", "A.late"), "h", "x", 1));
        Symbol early = new Symbol(Symbol.idOf("demo", "A.java", "A.early"), "demo", "A.java", "java",
                SymbolKind.METHOD, "e", "A.early", "void e()", "", 1, 2, List.of(), "h");
        store.upsert(early, new Skeleton(early.id(), "h", "void e()", 2));

        List<Symbol> syms = store.symbolsInFile("demo", "A.java");
        assertThat(syms).extracting(Symbol::startLine).isSorted();
    }

    @Test
    void summaryRoundTrips() {
        Symbol s = symbol("A.sum", "h1");
        store.upsert(s, new Skeleton(s.id(), "h1", "void m()", 3));
        store.saveSummary(new Summary(s.id(), "h1", "Summarises m", 42));

        Optional<Summary> got = store.findSummary(s.id());
        assertThat(got).get().satisfies(sm -> {
            assertThat(sm.text()).isEqualTo("Summarises m");
            assertThat(sm.buildTokens()).isEqualTo(42);
        });
    }

    @Test
    void deleteCascadesToSkeletonAndSummary() {
        Symbol s = symbol("A.del", "h1");
        store.upsert(s, new Skeleton(s.id(), "h1", "void m()", 3));
        store.saveSummary(new Summary(s.id(), "h1", "s", 1));

        store.deleteSymbol(s.id());

        assertThat(store.findSymbol(s.id())).isEmpty();
        assertThat(store.findSkeleton(s.id())).isEmpty();
        assertThat(store.findSummary(s.id())).isEmpty();
    }

    private static Symbol symbolIn(String repo, String file, String path) {
        return new Symbol(Symbol.idOf(repo, file, path), repo, file, "java", SymbolKind.METHOD, "m", path,
                "void m()", "", 1, 2, List.of(), "h");
    }

    private void callEdge(Symbol caller, Symbol target) {
        store.upsert(caller, new Skeleton(caller.id(), "h", "void m()", 1));
        store.upsert(target, new Skeleton(target.id(), "h", "void m()", 1));
        store.replaceEdgesFrom(caller.id(), List.of(new CodeEdge(caller.repo(), caller.id(), target.id(),
                target.name(), "calls", null, null, null)));
        assertThat(store.callersOf(target.id())).containsExactly(caller.id());
    }

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void f051_aDeferredDrainResolvesOnlyTheReopenedNamesNotEveryUnboundEdgeOfTheRepo() {
        Symbol caller = new Symbol(Symbol.idOf("f051", "C.java", "C#run()"), "f051", "C.java", "java", SymbolKind.METHOD,
                "run", "C#run()", "void run()", "", 1, 2, List.of(), "h");
        Symbol alpha = new Symbol(Symbol.idOf("f051", "A.java", "A#alpha()"), "f051", "A.java", "java", SymbolKind.METHOD,
                "alpha", "A#alpha()", "void alpha()", "", 1, 2, List.of(), "h");
        Symbol beta = new Symbol(Symbol.idOf("f051", "B.java", "B#beta()"), "f051", "B.java", "java", SymbolKind.METHOD,
                "beta", "B#beta()", "void beta()", "", 1, 2, List.of(), "h");
        for (Symbol x : List.of(caller, alpha, beta)) {
            store.upsert(x, new Skeleton(x.id(), "h", "void m()", 1));
        }
        store.saveRepoRoot("f051", "/tmp/tester-f051");
        store.replaceEdgesFrom(caller.id(), List.of(CodeEdge.call("f051", caller.id(), "alpha", 0, null),
                CodeEdge.call("f051", caller.id(), "beta", 0, null)));
        jdbc.update("INSERT INTO edge_reopen_pending (repo, dst_name) VALUES ('f051', 'alpha')");

        store.drainPendingReopen("f051", 100);

        assertThat(store.callersOf(alpha.id())).containsExactly(caller.id());
        assertThat(store.callersOf(beta.id())).as("beta was not reopened, so the drain must not touch it").isEmpty();
    }

    @Test
    void f035_deletingASymbolRemovesItsOutgoingEdges() {
        Symbol caller = symbolIn("f035a", "C.java", "C.run()");
        Symbol target = symbolIn("f035a", "T.java", "T.hit()");
        callEdge(caller, target);

        store.deleteSymbol(caller.id());

        assertThat(store.callersOf(target.id())).isEmpty();
    }

    @Test
    void f035_deletingAFileRemovesTheOutgoingEdgesOfItsSymbols() {
        Symbol caller = symbolIn("f035b", "C.java", "C.run()");
        Symbol target = symbolIn("f035b", "T.java", "T.hit()");
        callEdge(caller, target);

        store.deleteFile("f035b", "C.java");

        assertThat(store.callersOf(target.id())).isEmpty();
    }
}
