package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.ReviewRule;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Discovers scoped review rules in repository Markdown at a revision (S4.3). */
@Component
public class ReviewRuleResolver {

    private static final int MAX_TEXT = 300;
    private static final Pattern ITEM = Pattern.compile("^\\s*(?:[-*+]|\\d+[.)])\\s+(.*)$");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern BRACKET_ID = Pattern.compile("^\\[([A-Za-z][A-Za-z0-9_.-]*)]\\s*");
    private static final Pattern COLON_ID = Pattern.compile("^([A-Za-z][A-Za-z0-9_.-]*):\\s+");
    private static final Pattern FORBID = Pattern.compile("forbid:\\s*`([^`]+)`");
    private static final Pattern SEVERITY = Pattern.compile("severity:\\s*(high|medium|low|info)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)#\\s]+\\.md)(?:#[^)]*)?\\)");
    private static final Pattern APPLY_TO = Pattern.compile("^applyTo:\\s*(.*)$");

    private final VcsClient vcs;

    public ReviewRuleResolver(VcsClient vcs) {
        this.vcs = vcs;
    }

    private enum Kind { RULES_DIR, RULES_GLOB, GUIDE_DIR, GUIDE_GLOBAL }

    /** Every rule defined at {@code revision} (null = working tree), in file then item order. */
    public List<ReviewRule> discover(String root, String revision) {
        List<String> files = vcs.listFiles(root, revision);
        Set<String> present = new HashSet<>(files);
        List<ReviewRule> out = new ArrayList<>();
        for (String path : files.stream().sorted().toList()) {
            Kind kind = kindOf(path);
            if (kind == null) {
                continue;
            }
            String text = vcs.readFile(root, revision, path);
            if (text != null) {
                parse(path, kind, text, present, out);
            }
        }
        return out;
    }

    /** True for a file this resolver reads rules from. */
    public static boolean isRuleFile(String path) {
        return path != null && kindOf(path) != null;
    }

    private static Kind kindOf(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (name.equals("REVIEW.md")) {
            return Kind.RULES_DIR;
        }
        if (path.startsWith(".github/instructions/") && name.endsWith(".instructions.md")
                || path.startsWith(".dylext/rules/") && name.endsWith(".md") && path.indexOf('/', 14) < 0) {
            return Kind.RULES_GLOB;
        }
        if (name.equals("AGENTS.md") || name.equals("CLAUDE.md")) {
            return Kind.GUIDE_DIR;
        }
        return path.equals(".github/copilot-instructions.md") ? Kind.GUIDE_GLOBAL : null;
    }

    private static void parse(String path, Kind kind, String text, Set<String> present, List<ReviewRule> out) {
        List<String> lines = text.lines().toList();
        int start = 0;
        List<String> globs = List.of();
        if (!lines.isEmpty() && lines.get(0).strip().equals("---")) {
            for (int i = 1; i < lines.size(); i++) {
                if (lines.get(i).strip().equals("---")) {
                    start = i + 1;
                    break;
                }
                Matcher m = APPLY_TO.matcher(lines.get(i).strip());
                if (m.matches()) {
                    globs = splitGlobs(m.group(1));
                }
            }
        }
        String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
        String scopeDir = switch (kind) {
            case RULES_DIR, GUIDE_DIR -> dir;
            case GUIDE_GLOBAL -> "";
            case RULES_GLOB -> globs.isEmpty() ? "" : null;
        };
        List<String> scopeGlobs = scopeDir == null ? globs : List.of();
        int specificity = scopeDir != null ? depth(scopeDir) * 2 : literalDepth(globs) * 2 + 1;
        boolean guide = kind == Kind.GUIDE_DIR || kind == Kind.GUIDE_GLOBAL;

        boolean fenced = false;
        int reviewLevel = 0;
        int index = 0;
        for (int i = start; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.strip().startsWith("```")) {
                fenced = !fenced;
                continue;
            }
            if (fenced) {
                continue;
            }
            Matcher h = HEADING.matcher(line);
            if (h.matches()) {
                int level = h.group(1).length();
                if (h.group(2).toLowerCase(Locale.ROOT).contains("review")) {
                    reviewLevel = level;
                } else if (reviewLevel > 0 && level <= reviewLevel) {
                    reviewLevel = 0;
                }
                continue;
            }
            Matcher item = ITEM.matcher(line);
            if (!item.matches() || guide && reviewLevel == 0) {
                continue;
            }
            StringBuilder body = new StringBuilder(item.group(1).strip());
            while (i + 1 < lines.size() && isContinuation(lines.get(i + 1))) {
                body.append(' ').append(lines.get(++i).strip());
            }
            index++;
            out.add(rule(path, index, body.toString(), scopeDir, scopeGlobs, present, dir, specificity));
        }
    }

    private static boolean isContinuation(String next) {
        return !next.isBlank() && Character.isWhitespace(next.charAt(0)) && !ITEM.matcher(next).matches()
                && !next.strip().startsWith("```");
    }

    private static ReviewRule rule(String path, int index, String body, String scopeDir, List<String> globs,
                                   Set<String> present, String dir, int specificity) {
        String id = null;
        Matcher b = BRACKET_ID.matcher(body);
        Matcher c = COLON_ID.matcher(body);
        if (b.find()) {
            id = b.group(1);
            body = body.substring(b.end());
        } else if (c.find() && c.group(1).matches(".*[0-9-].*")) {
            id = c.group(1);
            body = body.substring(c.end());
        }
        Matcher f = FORBID.matcher(body);
        String forbid = f.find() ? f.group(1) : null;
        Matcher s = SEVERITY.matcher(body);
        String severity = s.find() ? s.group(1).toLowerCase(Locale.ROOT) : "medium";
        List<String> missing = new ArrayList<>();
        Matcher l = LINK.matcher(body);
        while (l.find()) {
            String target = l.group(1);
            if (target.contains("://") || target.startsWith("/")) {
                continue;
            }
            String resolved = normalize(dir.isEmpty() ? target : dir + "/" + target);
            if (resolved != null && !present.contains(resolved)) {
                missing.add(resolved);
            }
        }
        String text = FORBID.matcher(body).replaceAll("");
        text = SEVERITY.matcher(text).replaceAll("").replaceAll("\\s+", " ").strip();
        if (text.length() > MAX_TEXT) {
            text = text.substring(0, MAX_TEXT);
        }
        return new ReviewRule(id != null ? id : path + "#" + index, id != null, path, scopeDir, globs, text, forbid,
                severity, missing, specificity);
    }

    /** True when the rule's scope contains {@code path} (repo-relative). */
    public static boolean applies(ReviewRule rule, String path) {
        if (path == null) {
            return false;
        }
        if (rule.scopeDir() != null) {
            return rule.scopeDir().isEmpty() || path.startsWith(rule.scopeDir() + "/");
        }
        Path p = Path.of(path);
        for (String g : rule.globs()) {
            if (matcher(g).matches(p) || g.startsWith("**/") && matcher(g.substring(3)).matches(p)) {
                return true;
            }
        }
        return false;
    }

    private static PathMatcher matcher(String glob) {
        return FileSystems.getDefault().getPathMatcher("glob:" + glob);
    }

    private static List<String> splitGlobs(String raw) {
        String v = raw.strip();
        if (v.length() >= 2 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'"))) {
            v = v.substring(1, v.length() - 1);
        }
        List<String> out = new ArrayList<>();
        for (String g : v.split(",")) {
            if (!g.isBlank()) {
                out.add(g.strip());
            }
        }
        return out;
    }

    private static int depth(String dir) {
        return dir.isEmpty() ? 0 : dir.split("/").length;
    }

    private static int literalDepth(List<String> globs) {
        int best = 0;
        for (String g : globs) {
            int d = 0;
            for (String seg : g.split("/")) {
                if (seg.contains("*") || seg.contains("?") || seg.contains("{") || seg.contains("[")) {
                    break;
                }
                d++;
            }
            best = Math.max(best, Math.min(d, depth(g) - 1));
        }
        return Math.max(best, 0);
    }

    private static String normalize(String path) {
        java.util.Deque<String> parts = new java.util.ArrayDeque<>();
        for (String seg : path.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) {
                continue;
            }
            if (seg.equals("..")) {
                if (parts.isEmpty()) {
                    return null;
                }
                parts.removeLast();
            } else {
                parts.addLast(seg);
            }
        }
        return String.join("/", parts);
    }
}
