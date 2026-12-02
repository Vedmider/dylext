package io.github.vedmider.dylext.domain.model;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Whether a repo-relative path is test code: one rule for review and the graph's test classification (S5.3). */
public final class TestPaths {

    private static final Set<String> TEST_DIRS = Set.of("test", "tests", "__tests__", "testing");
    private static final Pattern TEST_FILE = Pattern.compile(
            "(.+(Test|Tests|IT|TestCase)\\.[^.]+)|(Test[A-Z].*\\.[^.]+)|(test_.+\\.py)|(.+_test\\.(py|go))"
                    + "|(conftest\\.py)|(.+\\.(test|spec)\\.[^.]+)");

    private TestPaths() {
    }

    public static boolean isTest(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String[] parts = path.replace('\\', '/').split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (TEST_DIRS.contains(parts[i].toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return TEST_FILE.matcher(parts[parts.length - 1]).matches();
    }
}
