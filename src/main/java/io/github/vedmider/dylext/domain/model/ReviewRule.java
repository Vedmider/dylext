package io.github.vedmider.dylext.domain.model;

import java.util.List;

/**
 * One review rule from a repository Markdown file (S4.3). Scope is either a directory subtree ({@code scopeDir},
 * "" = whole repo) or a list of repo-relative globs; {@code forbid} (regex) makes it machine-checkable.
 */
public record ReviewRule(String ruleId, boolean explicitId, String source, String scopeDir, List<String> globs,
                         String text, String forbid, String severity, List<String> missingReferences,
                         int specificity, String fullText, boolean truncated, boolean localOnly, String linkedText) {

    public ReviewRule {
        globs = globs == null ? List.of() : List.copyOf(globs);
        missingReferences = missingReferences == null ? List.of() : List.copyOf(missingReferences);
        fullText = fullText == null ? text : fullText;
    }

    public ReviewRule(String ruleId, boolean explicitId, String source, String scopeDir, List<String> globs,
                      String text, String forbid, String severity, List<String> missingReferences, int specificity) {
        this(ruleId, explicitId, source, scopeDir, globs, text, forbid, severity, missingReferences, specificity,
                text, false, false, null);
    }

    /** S5.22: the rule as read from a git-ignored local file, and/or with its linked doc's first section. */
    public ReviewRule with(boolean local, String linked) {
        return new ReviewRule(ruleId, explicitId, source, scopeDir, globs, text, forbid, severity, missingReferences,
                specificity, fullText, truncated, local, linked);
    }

    public boolean checkable() {
        return forbid != null;
    }
}
