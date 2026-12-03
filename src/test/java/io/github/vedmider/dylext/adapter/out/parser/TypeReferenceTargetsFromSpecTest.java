package io.github.vedmider.dylext.adapter.out.parser;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.model.Symbol;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S2.12-references-type-edges.md (wire shape). */
class TypeReferenceTargetsFromSpecTest {

    private static final String SRC = """
            package app;
            import lib.Job;
            import java.util.List;
            public class Use<T> {
              private Queue queue;
              public Result run(Job job, List<Item> items, int n, String s, T t) {
                Local l = (Local) null;
                var v = new Made();
                return null;
              }
              Use self() { return this; }
            }
            """;

    private static List<String> targets(String symbolPathPrefix) {
        return new JavaSkeletonExtractor().extract("r", "app/Use.java", SRC).stream()
                .filter(s -> s.symbolPath().startsWith(symbolPathPrefix)).findFirst().map(Symbol::callTargets)
                .orElseThrow();
    }

    @Test
    void parameterReturnLocalGenericAndCreatedTypesAreQualifiedTypeReferences() {
        List<String> refs = targets("app.Use#run").stream().filter(t -> t.startsWith("^")).toList();
        assertThat(refs).containsExactlyInAnyOrder("^app.Result", "^lib.Job", "^app.Item", "^app.Local", "^app.Made");
    }

    @Test
    void aFieldTypeIsATypeReference() {
        assertThat(targets("app.Use#queue")).contains("^app.Queue");
    }

    @Test
    void jdkNamesPrimitivesTypeVariablesAndTheOwnTypeAreNotEmitted() {
        assertThat(targets("app.Use#self")).noneMatch(t -> t.startsWith("^"));
        assertThat(targets("app.Use#run")).noneMatch(t -> t.equals("^app.String") || t.endsWith(".T")
                || t.endsWith(".List") || t.endsWith(".var"));
    }

    @Test
    void scopedTypesUseTheWildcardAndOnDemandImportsListTheCandidatePackages() {
        String src = "package a;\nimport b.*;\nimport c.d.*;\nclass K { void m(Outer.Inner i, Far f) {} }\n";
        List<String> t = new JavaSkeletonExtractor().extract("r", "a/K.java", src).stream()
                .filter(s -> s.symbolPath().startsWith("a.K#m")).findFirst().orElseThrow().callTargets();
        assertThat(t).contains("^*.Inner", "^a|b|c.d.Far");
    }

    @Test
    void declaredSupertypesAreTargetsOfTheTypeSymbol() {
        String src = "package p;\npublic class Impl extends Base implements Port, java.io.Serializable {}\n";
        List<String> t = new JavaSkeletonExtractor().extract("r", "p/Impl.java", src).stream()
                .filter(s -> s.symbolPath().equals("p.Impl")).findFirst().orElseThrow().callTargets();
        assertThat(t).containsExactlyInAnyOrder("<:p.Base", "<:p.Port", "<:*.Serializable");
    }
}
