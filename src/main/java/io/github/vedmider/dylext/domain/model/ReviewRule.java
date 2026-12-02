package io.github.vedmider.dylext.domain.model;

import java.util.List;

/**
 * One review rule from a repository Markdown file (S4.3). Scope is either a directory subtree ({@code scopeDir},
 * "" = whole repo) or a list of repo-relative globs; {@code forbid} (regex) makes it machine-checkable.
 */
public record ReviewRule(String ruleId, boolean explicitId, String source, String scopeDir, List<String> globs,
                         String text, String forbid, String severity, List<String> missingReferences,
                         int specificity) {

    public ReviewRule {
        globs = globs == null ? List.of() : List.copyOf(globs);
        missingReferences = missingReferences == null ? List.of() : List.copyOf(missingReferences);
    }

    public boolean checkable() {
        return forbid != null;
    }
}
