package io.github.vedmider.dylext.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Authored from specs/S5.3-untested-change-per-symbol.md (UC-G3.4, UC-G3.5). */
class TestPathsTest {

    @ParameterizedTest
    @ValueSource(strings = {"src/main/java/contest/Foo.java", "latest/A.java", "attestation/B.java",
            "src/main/java/p/Testimony.java", "src/protest.py", "docs/testing-guide.md.java"})
    void directoriesAndNamesThatOnlyContainTheWordTestAreCode(String path) {
        assertThat(TestPaths.isTest(path)).as(path).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"src/test/java/p/FooTest.java", "src/p/FooIT.java", "FooTests.java", "TestFoo.java",
            "pkg/test_foo.py", "pkg/foo_test.py", "conftest.py", "cmd/foo_test.go", "web/foo.spec.ts",
            "web/foo.test.js", "tests/helpers.py", "web/__tests__/a.js", "src/testing/Fixtures.java",
            "src/p/FooTestCase.java"})
    void conventionalTestFilesAreTests(String path) {
        assertThat(TestPaths.isTest(path)).as(path).isTrue();
    }
}
