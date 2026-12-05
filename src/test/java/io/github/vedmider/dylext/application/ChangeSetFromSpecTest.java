package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.adapter.out.parser.JavaSkeletonExtractor;
import io.github.vedmider.dylext.adapter.out.vcs.JGitClient;
import io.github.vedmider.dylext.config.LanguageProperties;
import io.github.vedmider.dylext.domain.model.ChangeSet;
import io.github.vedmider.dylext.domain.model.ChangeSet.ChangedFile;
import io.github.vedmider.dylext.domain.model.ChangeSet.SymbolChange;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SkeletonExtractor;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** S4.1: diff hunks mapped to symbols for a commit and for the working tree. */
class ChangeSetFromSpecTest {

    private static final String V1 = """
            package p;

            public class Greeter {
                public String greet(String who) {
                    return "hi " + who;
                }

                public int size() {
                    return 1;
                }

                public void drop() {
                    System.out.println("x");
                }
            }
            """;

    @TempDir
    Path dir;

    private Git git;
    private ChangeSetService service;

    @BeforeEach
    void setUp() throws Exception {
        git = Git.init().setDirectory(dir.toFile()).call();
        DigestStore store = mock(DigestStore.class);
        when(store.repoRoot("r")).thenReturn(Optional.of(dir.toString()));
        SkeletonExtractor deadPython = new SkeletonExtractor() {
            public List<Symbol> extract(String repo, String filePath, String source) {
                throw new IllegalStateException("unreachable");
            }

            public String language() {
                return "python";
            }

            public boolean healthy() {
                return false;
            }
        };
        LanguageRouter router = new LanguageRouter(List.of(new JavaSkeletonExtractor(), deadPython),
                new LanguageProperties());
        service = new ChangeSetService(store, new JGitClient(), router);
    }

    private void write(String path, String text) throws Exception {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private String commit(String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        return git.commit().setMessage(msg).setSign(false).call().getName();
    }

    private static List<SymbolChange> symbols(ChangeSet cs) {
        return cs.changedFiles().stream().flatMap(f -> f.symbols().stream()).toList();
    }

    private static SymbolChange named(ChangeSet cs, String name) {
        return symbols(cs).stream().filter(s -> s.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no change for " + name + " in " + symbols(cs)));
    }

    @Test
    void aBodyEditMapsToTheMethodNotItsClass() throws Exception {
        write("src/p/Greeter.java", V1);
        commit("c1");
        write("src/p/Greeter.java", V1.replace("\"hi \" + who", "\"hello \" + who"));

        ChangeSet cs = service.build("r", null, null);

        assertThat(cs.mode()).isEqualTo(ChangeSet.WORKING_TREE);
        assertThat(cs.isDirty()).isTrue();
        assertThat(symbols(cs)).extracting(SymbolChange::name, SymbolChange::symbolChange)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("greet", "body_changed"));
        assertThat(cs.affectedSymbolIds()).singleElement().asString().endsWith("#greet(String)");
    }

    @Test
    void signatureChangeAdditionAndRemovalAreClassified() throws Exception {
        write("src/p/Greeter.java", V1);
        commit("c1");
        String v2 = V1.replace("public int size() {", "public long size(int unit) {")
                .replace("""
                            public void drop() {
                                System.out.println("x");
                            }
                        """, """
                            public void fresh() {
                                System.out.println("y");
                            }
                        """);
        write("src/p/Greeter.java", v2);
        String c2 = commit("c2");

        ChangeSet cs = service.build("r", "commit", c2);

        assertThat(cs.headRevision()).isEqualTo(c2);
        assertThat(named(cs, "size").symbolChange()).isEqualTo("signature_changed");
        assertThat(named(cs, "fresh").symbolChange()).isEqualTo("added");
        SymbolChange drop = named(cs, "drop");
        assertThat(drop.symbolChange()).isEqualTo("removed");
        assertThat(drop.afterId()).isNull();
        assertThat(drop.beforeId()).endsWith("#drop()");
        assertThat(cs.affectedSymbolIds()).contains(drop.beforeId());
    }

    @Test
    void aRenamedFileYieldsMovedSymbolsAndARenamedMethodYieldsRenamed() throws Exception {
        write("src/p/Greeter.java", V1);
        commit("c1");
        Files.createDirectories(dir.resolve("src/q"));
        Files.move(dir.resolve("src/p/Greeter.java"), dir.resolve("src/q/Greeter.java"));
        String c2 = commit("move");
        write("src/q/Greeter.java", V1.replace("public int size()", "public int count()"));
        String c3 = commit("rename method");

        ChangeSet moved = service.build("r", "commit", c2);
        ChangedFile f = moved.changedFiles().get(0);
        assertThat(f.changeType()).isEqualTo("renamed");
        assertThat(named(moved, "greet").symbolChange()).isEqualTo("moved");
        assertThat(named(moved, "greet").beforeId()).contains("src/p/Greeter.java");
        assertThat(named(moved, "greet").afterId()).contains("src/q/Greeter.java");

        ChangeSet renamed = service.build("r", "commit", c3);
        SymbolChange count = named(renamed, "count");
        assertThat(count.symbolChange()).isEqualTo("renamed");
        assertThat(count.beforeId()).endsWith("#size()");
        assertThat(count.afterId()).endsWith("#count()");
        assertThat(symbols(renamed)).hasSize(1);
    }

    @Test
    void aRenameWithASmallEditIsRenamed() throws Exception {
        String calc = """
                package p;
                public class Calc {
                    public int computeTotal(int a, int b) {
                        int sum = a + b;
                        int tax = sum / 10;
                        int fee = 2;
                        return sum + tax + fee;
                    }
                }
                """;
        write("src/p/Calc.java", calc);
        commit("c1");
        write("src/p/Calc.java", calc.replace("computeTotal", "calculateTotal").replace("int fee = 2;", "int fee = 3;"));
        ChangeSet cs = service.build("r", "commit", commit("rename + edit"));

        SymbolChange c = named(cs, "calculateTotal");
        assertThat(c.symbolChange()).isEqualTo("renamed");
        assertThat(c.beforeId()).endsWith("#computeTotal(int,int)");
        assertThat(symbols(cs)).hasSize(1);
    }

    @Test
    void aBodyOfExactlyTheMinimumTokenCountIsStillMatchedFuzzily() throws Exception {
        String method = "    public int computeTotal(int a, int b) {\n        int c = 1;\n        int d = 1;\n"
                + "        int e = 1;\n        return a;\n    }";
        assertThat(ChangeSetService.tokens(method.strip())).as("fixture sits exactly on the bound")
                .hasSize(ChangeSetService.MIN_FUZZY_TOKENS);
        write("src/p/Calc.java", "package p;\npublic class Calc {\n" + method + "\n}\n");
        commit("c1");
        write("src/p/Calc.java", "package p;\npublic class Calc {\n"
                + method.replace("computeTotal", "calculateTotal").replace("int e = 1;", "int e = 2;") + "\n}\n");

        ChangeSet cs = service.build("r", null, null);

        assertThat(named(cs, "calculateTotal").symbolChange()).isEqualTo("renamed");
    }

    @Test
    void aMethodMovedToAnotherClassIsNotARename() throws Exception {
        String body = "        int sum = a + b;\n        int tax = sum / 10;\n        int fee = 2;\n"
                + "        return sum + tax + fee;\n";
        write("src/p/Two.java", "package p;\nclass A {\n    int total(int a, int b) {\n" + body + "    }\n}\n"
                + "class B {\n}\n");
        commit("c1");
        write("src/p/Two.java", "package p;\nclass A {\n}\nclass B {\n    int totalOf(int a, int b) {\n" + body
                + "    }\n}\n");

        ChangeSet cs = service.build("r", null, null);

        assertThat(symbols(cs)).extracting(SymbolChange::symbolChange).doesNotContain("renamed");
        assertThat(named(cs, "totalOf").symbolChange()).isEqualTo("added");
    }

    @Test
    void aLargeRewriteIsRemovedPlusAdded() throws Exception {
        write("src/p/Calc.java", "package p;\npublic class Calc {\n    public int computeTotal(int a, int b) {\n"
                + "        int sum = a + b;\n        return sum * 2;\n    }\n}\n");
        commit("c1");
        write("src/p/Calc.java", "package p;\npublic class Calc {\n    public String describe(String who) {\n"
                + "        StringBuilder sb = new StringBuilder(\"hello \");\n        sb.append(who).append('!');\n"
                + "        return sb.toString();\n    }\n}\n");
        ChangeSet cs = service.build("r", "commit", commit("rewrite"));

        assertThat(named(cs, "describe").symbolChange()).isEqualTo("added");
        assertThat(named(cs, "computeTotal").symbolChange()).isEqualTo("removed");
    }

    @Test
    void reformattingAOneLineClassPairsBothSymbolsInsteadOfReportingAnAddition() throws Exception {
        write("src/p/T.java", "package p;\npublic class T { public void hot(){} }\n");
        commit("c1");
        write("src/p/T.java", "package p;\npublic class T {\n  public void hot(){\n    int x = 1;\n  }\n}\n");

        ChangeSet cs = service.build("r", null, null);

        assertThat(symbols(cs)).extracting(SymbolChange::name, SymbolChange::symbolChange)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("T", "body_changed"),
                        org.assertj.core.groups.Tuple.tuple("hot", "body_changed"));
    }

    @Test
    void binaryUnsupportedAndUnreachableFilesAreListedAsUnmapped() throws Exception {
        write("README.md", "a\n");
        Files.write(dir.resolve("img.bin"), new byte[] {0, 1, 0});
        write("tool.py", "def a():\n    return 1\n");
        commit("c1");
        write("README.md", "b\n");
        Files.write(dir.resolve("img.bin"), new byte[] {0, 2, 0});
        write("tool.py", "def a():\n    return 2\n");

        ChangeSet cs = service.build("r", "working_tree", null);

        assertThat(cs.changedFiles()).extracting(ChangedFile::newPath, ChangedFile::unmapped)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("README.md", "unsupported"),
                        org.assertj.core.groups.Tuple.tuple("img.bin", "binary"),
                        org.assertj.core.groups.Tuple.tuple("tool.py", "parser_unreachable"));
        assertThat(cs.affectedSymbolIds()).isEmpty();
    }

    @Test
    void theSameInputsGiveTheSameIdAndACleanTreeIsEmpty() throws Exception {
        write("src/p/Greeter.java", V1);
        String c1 = commit("c1");

        ChangeSet clean = service.build("r", null, null);
        assertThat(clean.isDirty()).isFalse();
        assertThat(clean.changedFiles()).isEmpty();

        ChangeSet a = service.build("r", "commit", c1);
        ChangeSet b = service.build("r", "commit", "HEAD");
        assertThat(a.baseRevision()).isNull();
        assertThat(a.changesetId()).isEqualTo(b.changesetId());
        assertThat(a.changesetId()).isNotEqualTo(clean.changesetId());
        assertThat(named(a, "greet").symbolChange()).isEqualTo("added");
    }

    @Test
    void unknownRepoAndUnresolvableCommitAreRejected() throws Exception {
        write("a.txt", "x\n");
        commit("c1");

        assertThatThrownBy(() -> service.build("nope", null, null))
                .isInstanceOf(java.util.NoSuchElementException.class);
        assertThatThrownBy(() -> service.build("r", "commit", "deadbeef"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.build("r", "sideways", null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
