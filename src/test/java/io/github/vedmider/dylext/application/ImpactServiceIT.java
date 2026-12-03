package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;

import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class ImpactServiceIT extends SharedPostgresTestBase {


    @Autowired
    private IndexUseCase index;

    @Autowired
    private ImpactUseCase impact;

    private static final String SERVICE = """
            package demo;
            public class Greeter {
                public String greet(String who) { return build(who); }
                public String build(String who) { return "hi " + who; }
            }
            """;

    private static final String CALLER = """
            package demo;
            public class Caller {
                public String run() { return new Greeter().greet("x"); }
            }
            """;

    private static final String TEST = """
            package demo;
            public class GreeterTest {
                public void checksGreeting() { new Greeter().greet("y"); }
            }
            """;

    private String indexFixture(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Greeter.java"), SERVICE);
        Files.writeString(dir.resolve("demo/Caller.java"), CALLER);
        Files.writeString(dir.resolve("demo/GreeterTest.java"), TEST);
        String repo = "imp";
        index.index(repo, dir.toString());
        return repo;
    }

    @Test
    void resolvesCallersOfASymbol(@TempDir Path dir) throws IOException {
        String repo = indexFixture(dir);
        String greetId = "imp:demo/Greeter.java:demo.Greeter#greet(String)";

        Impact i = impact.impactOf(greetId);

        assertThat(i.callers())
                .contains("imp:demo/Caller.java:demo.Caller#run()",
                        "imp:demo/GreeterTest.java:demo.GreeterTest#checksGreeting()");
    }

    @Test
    void separatesTestsFromOrdinaryCallers(@TempDir Path dir) throws IOException {
        String repo = indexFixture(dir);
        String greetId = "imp:demo/Greeter.java:demo.Greeter#greet(String)";

        Impact i = impact.impactOf(greetId);

        assertThat(i.tests()).containsExactly("imp:demo/GreeterTest.java:demo.GreeterTest#checksGreeting()");
    }

    @Test
    void internalCallIsResolvedToo(@TempDir Path dir) throws IOException {
        String repo = indexFixture(dir);
        String buildId = "imp:demo/Greeter.java:demo.Greeter#build(String)";

        Impact i = impact.impactOf(buildId);

        assertThat(i.callers()).contains("imp:demo/Greeter.java:demo.Greeter#greet(String)");
    }

    @Test
    void aggregatesBlastRadiusForAClassSymbol(@TempDir Path dir) throws IOException {
        String repo = indexFixture(dir);
        String classId = "imp:demo/Greeter.java:demo.Greeter";

        Impact i = impact.impactOf(classId);

        assertThat(i.callers())
                .contains("imp:demo/Caller.java:demo.Caller#run()",
                        "imp:demo/GreeterTest.java:demo.GreeterTest#checksGreeting()");
        assertThat(i.tests())
                .contains("imp:demo/GreeterTest.java:demo.GreeterTest#checksGreeting()");
        assertThat(i.callers())
                .noneMatch(c -> c.startsWith("imp:demo/Greeter.java:demo.Greeter#"));
    }

    @Test
    void overloadsResolveByCallSiteArity(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Greeter.java"), """
                package demo;
                public class Greeter {
                    public String greet(String who) { return who; }
                    public String greet(String who, int times) { return who + times; }
                }
                """);
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    public String one() { return new Greeter().greet("x"); }
                    public String two() { return new Greeter().greet("x", 2); }
                }
                """);
        index.index("ovl-arity", dir.toString());

        Impact one = impact.impactOf("ovl-arity:demo/Greeter.java:demo.Greeter#greet(String)");
        Impact two = impact.impactOf("ovl-arity:demo/Greeter.java:demo.Greeter#greet(String,int)");

        assertThat(one.callers()).contains("ovl-arity:demo/Caller.java:demo.Caller#one()")
                .doesNotContain("ovl-arity:demo/Caller.java:demo.Caller#two()");
        assertThat(two.callers()).contains("ovl-arity:demo/Caller.java:demo.Caller#two()")
                .doesNotContain("ovl-arity:demo/Caller.java:demo.Caller#one()");
    }

    @Test
    void varargsCallersAreResolvedRegardlessOfArgumentCount(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Log.java"), """
                package demo;
                public class Log {
                    static void log(String... xs) { }
                }
                """);
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    void many() { Log.log("a", "b", "c"); }
                    void none() { Log.log(); }
                }
                """);
        index.index("va", dir.toString());

        Impact i = impact.impactOf("va:demo/Log.java:demo.Log#log(String...)");

        assertThat(i.callers()).contains("va:demo/Caller.java:demo.Caller#many()",
                "va:demo/Caller.java:demo.Caller#none()");
    }

    @Test
    void sameArityOverloadResolvesByInferredLiteralType(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Greeter.java"), """
                package demo;
                public class Greeter {
                    public String greet(String who) { return who; }
                    public String greet(int who) { return "" + who; }
                }
                """);
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    public String s() { return new Greeter().greet("x"); }
                    public String i() { return new Greeter().greet(7); }
                }
                """);
        index.index("ovl-type", dir.toString());

        Impact str = impact.impactOf("ovl-type:demo/Greeter.java:demo.Greeter#greet(String)");
        Impact in = impact.impactOf("ovl-type:demo/Greeter.java:demo.Greeter#greet(int)");

        assertThat(str.callers()).contains("ovl-type:demo/Caller.java:demo.Caller#s()")
                .doesNotContain("ovl-type:demo/Caller.java:demo.Caller#i()");
        assertThat(in.callers()).contains("ovl-type:demo/Caller.java:demo.Caller#i()")
                .doesNotContain("ovl-type:demo/Caller.java:demo.Caller#s()");
        assertThat(str.ambiguousOverload()).isFalse();
        assertThat(in.ambiguousOverload()).isFalse();
    }

    @Test
    void unsplittableSameArityOverloadFansOutAndFlagsAmbiguous(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Greeter.java"), """
                package demo;
                public class Greeter {
                    public String greet(String who) { return who; }
                    public String greet(int who) { return "" + who; }
                }
                """);
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    public String via(String who) { return new Greeter().greet(pick(who)); }
                    private static String pick(String w) { return w; }
                }
                """);
        index.index("ovl-amb", dir.toString());

        Impact str = impact.impactOf("ovl-amb:demo/Greeter.java:demo.Greeter#greet(String)");
        Impact in = impact.impactOf("ovl-amb:demo/Greeter.java:demo.Greeter#greet(int)");

        String via = "ovl-amb:demo/Caller.java:demo.Caller#via(String)";
        assertThat(str.callers()).contains(via);
        assertThat(in.callers()).contains(via);
        assertThat(str.ambiguousOverload()).isTrue();
        assertThat(in.ambiguousOverload()).isTrue();
    }

    @Test
    void aFieldNamedLikeACalledMethodIsNeverACallTarget(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Port.java"),
                "package demo;\npublic interface Port { String retrieve(String q); }\n");
        Files.writeString(dir.resolve("demo/Harness.java"), """
                package demo;
                public class Harness {
                    private final Port retrieve;
                    public Harness(Port retrieve) { this.retrieve = retrieve; }
                    public int size() { return 1; }
                }
                """);
        Files.writeString(dir.resolve("demo/Service.java"), """
                package demo;
                public class Service {
                    private final Port retrieve;
                    public Service(Port retrieve) { this.retrieve = retrieve; }
                    public String answer(String q) { return retrieve.retrieve(q); }
                }
                """);
        index.index("fld", dir.toString());

        Impact harness = impact.impactOf("fld:demo/Harness.java:demo.Harness");

        assertThat(harness.callers()).noneMatch(c -> c.contains("demo.Service#answer"));
        assertThat(impact.impactOf("fld:demo/Port.java:demo.Port#retrieve(String)").callers())
                .contains("fld:demo/Service.java:demo.Service#answer(String)");
    }

    @Test
    void constructorCallsAreCallersOfTheClass(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Point.java"),
                "package demo;\npublic record Point(int x, int y) { }\n");
        Files.writeString(dir.resolve("demo/Box.java"), """
                package demo;
                public class Box {
                    private final int w;
                    public Box(int w) { this.w = w; }
                }
                """);
        Files.writeString(dir.resolve("demo/Factory.java"), """
                package demo;
                public class Factory {
                    public Point origin() { return new Point(0, 0); }
                    public Box unit() { return new Box(1); }
                }
                """);
        index.index("ctor", dir.toString());

        assertThat(impact.impactOf("ctor:demo/Point.java:demo.Point").callers())
                .contains("ctor:demo/Factory.java:demo.Factory#origin()");
        assertThat(impact.impactOf("ctor:demo/Box.java:demo.Box").callers())
                .contains("ctor:demo/Factory.java:demo.Factory#unit()");
    }

    @Test
    void aCallOnAnExternalTypeIsNotBoundToASameNamedRepoMethod(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Report.java"), """
                package demo;
                public class Report {
                    public static Report of(String row) { return new Report(); }
                }
                """);
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    public Object external() { return java.util.List.of("a"); }
                    public Object externalShort() { return Map.of("a"); }
                    public Report internal() { return Report.of("x"); }
                }
                """);
        index.index("ext", dir.toString());

        assertThat(impact.impactOf("ext:demo/Report.java:demo.Report#of(String)").callers())
                .contains("ext:demo/Caller.java:demo.Caller#internal()")
                .noneMatch(c -> c.contains("#external"));
    }

    @Test
    void anUnqualifiedCallPrefersTheCallersOwnClass(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Alpha.java"), """
                package demo;
                public class Alpha {
                    static int of(String s) { return 1; }
                    int use() { return of("x"); }
                }
                """);
        Files.writeString(dir.resolve("demo/Beta.java"), """
                package demo;
                public class Beta {
                    static int of(String s) { return 2; }
                }
                """);
        index.index("own", dir.toString());

        assertThat(impact.impactOf("own:demo/Alpha.java:demo.Alpha#of(String)").callers())
                .contains("own:demo/Alpha.java:demo.Alpha#use()");
        assertThat(impact.impactOf("own:demo/Beta.java:demo.Beta#of(String)").callers()).isEmpty();
    }

    @Test
    void aCallWhoseArityMatchesNoCandidateIsLeftUnresolved(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Harness.java"), """
                package demo;
                public class Harness {
                    double score(String q, int k) { return 0; }
                }
                """);
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    double read(java.util.OptionalDouble hit) { return hit.score(); }
                }
                """);
        index.index("ari", dir.toString());

        assertThat(impact.impactOf("ari:demo/Harness.java:demo.Harness#score(String,int)").callers()).isEmpty();
    }

    @Test
    void aNewImplementationAddedLaterIsLinkedToExistingCallers(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Port.java"),
                "package demo;\npublic interface Port { String fetch(String q); }\n");
        Files.writeString(dir.resolve("demo/Service.java"), """
                package demo;
                public class Service {
                    private final Port port;
                    public Service(Port port) { this.port = port; }
                    public String answer(String q) { return port.fetch(q); }
                }
                """);
        index.index("late", dir.toString());
        Files.writeString(dir.resolve("demo/Impl.java"), """
                package demo;
                public class Impl implements Port {
                    public String fetch(String q) { return q; }
                }
                """);
        index.index("late", dir.toString());

        assertThat(impact.impactOf("late:demo/Impl.java:demo.Impl#fetch(String)").callers())
                .contains("late:demo/Service.java:demo.Service#answer(String)");
        assertThat(impact.impactOf("late:demo/Port.java:demo.Port#fetch(String)").callers())
                .contains("late:demo/Service.java:demo.Service#answer(String)");
    }

    @Test
    void aClassImpactIncludesCallersThatReferenceOnlyItsInterface(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Port.java"),
                "package demo;\npublic interface Port { String fetch(String q); }\n");
        Files.writeString(dir.resolve("demo/Impl.java"), """
                package demo;
                public class Impl implements Port {
                    public String fetch(String q) { return q; }
                }
                """);
        Files.writeString(dir.resolve("demo/Service.java"), """
                package demo;
                public class Service {
                    private final Port port;
                    public Service(Port port) { this.port = port; }
                    public String answer(String q) { return port.fetch(q); }
                }
                """);
        index.index("viaport", dir.toString());

        var result = impact.impactOf("viaport:demo/Impl.java:demo.Impl");
        assertThat(result.callers()).contains("viaport:demo/Service.java:demo.Service#answer(String)");
        assertThat(result.ambiguousOverload()).isTrue();
    }

    @Test
    void methodReferencesAreCallers(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Fmt.java"), """
                package demo;
                public class Fmt {
                    public static String shout(String s) { return s.toUpperCase(); }
                }
                """);
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    public java.util.List<String> all(java.util.List<String> in) {
                        return in.stream().map(Fmt::shout).toList();
                    }
                }
                """);
        index.index("mref", dir.toString());

        assertThat(impact.impactOf("mref:demo/Fmt.java:demo.Fmt#shout(String)").callers())
                .contains("mref:demo/Caller.java:demo.Caller#all(java.util.List<String>)");
    }

    @Test
    void aVariableOfARepoTypeBindsOnlyToThatType(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/A.java"), "package demo;\npublic class A { public void save() {} }\n");
        Files.writeString(dir.resolve("demo/B.java"), "package demo;\npublic class B { public void save() {} }\n");
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    void run(A a) { a.save(); }
                }
                """);
        index.index("vrt", dir.toString());

        var onA = impact.impactOf("vrt:demo/A.java:demo.A#save()");
        assertThat(onA.callers()).containsExactly("vrt:demo/Caller.java:demo.Caller#run(A)");
        assertThat(onA.ambiguousOverload()).isFalse();
        assertThat(impact.impactOf("vrt:demo/B.java:demo.B#save()").callers()).isEmpty();
    }

    @Test
    void anInheritedMethodOnADeclaredSubtypeBindsToTheSupertype(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Base.java"), "package demo;\npublic class Base { public void run() {} }\n");
        Files.writeString(dir.resolve("demo/Sub.java"), "package demo;\npublic class Sub extends Base { }\n");
        Files.writeString(dir.resolve("demo/Other.java"), "package demo;\npublic class Other { public void run() {} }\n");
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    void go(Sub s) { s.run(); }
                }
                """);
        index.index("inh", dir.toString());

        assertThat(impact.impactOf("inh:demo/Base.java:demo.Base#run()").callers())
                .containsExactly("inh:demo/Caller.java:demo.Caller#go(Sub)");
        assertThat(impact.impactOf("inh:demo/Other.java:demo.Other#run()").callers()).isEmpty();
    }

    @Test
    void importedExternalTypeWinsOverSameNamedRepoType(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/List.java"), "package demo;\npublic class List { public void add(Object o) {} }\n");
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                import java.util.List;
                public class Caller {
                    void fill(List<String> xs, String s) { xs.add(s); }
                }
                """);
        Files.writeString(dir.resolve("demo/Local.java"), """
                package demo;
                public class Local {
                    void fill(List xs, Object o) { xs.add(o); }
                }
                """);
        index.index("imp", dir.toString());

        assertThat(impact.impactOf("imp:demo/List.java:demo.List#add(Object)").callers())
                .containsExactly("imp:demo/Local.java:demo.Local#fill(List,Object)");
    }

    @Test
    void aReceiverlessCallWithMoreCandidatesThanTheFanOutCapStaysUnresolved(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        for (int i = 0; i < 17; i++) {
            Files.writeString(dir.resolve("demo/K" + i + ".java"),
                    "package demo;\npublic class K" + i + " { public String describe() { return \"\"; } }\n");
        }
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    Object pick() { return null; }
                    String show() { return ((K0) pick()).describe(); }
                }
                """);
        index.index("cap", dir.toString());

        assertThat(impact.impactOf("cap:demo/K3.java:demo.K3#describe()").callers())
                .as("a 17-way fan-out on an unknown receiver carries no information").isEmpty();
    }

    @Test
    void argumentTypesPickTheOverload(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("demo"));
        Files.writeString(dir.resolve("demo/Store.java"), """
                package demo;
                public class Store {
                    public void put(String k, Order o) {}
                    public void put(String k, Integer n) {}
                }
                """);
        Files.writeString(dir.resolve("demo/Order.java"), "package demo;\npublic class Order { }\n");
        Files.writeString(dir.resolve("demo/Caller.java"), """
                package demo;
                public class Caller {
                    void run(Store store, String key, Order order) { store.put(key, order); }
                }
                """);
        index.index("ovl", dir.toString());

        var order = impact.impactOf("ovl:demo/Store.java:demo.Store#put(String,Order)");
        assertThat(order.callers()).containsExactly("ovl:demo/Caller.java:demo.Caller#run(Store,String,Order)");
        assertThat(order.ambiguousOverload()).isFalse();
        assertThat(impact.impactOf("ovl:demo/Store.java:demo.Store#put(String,Integer)").callers()).isEmpty();
    }
}
