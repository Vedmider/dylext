package io.github.vedmider.dylext.adapter.out.parser;

import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import io.github.vedmider.dylext.domain.model.Hashing;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.TestPaths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Java IMPORTS / TESTS / OVERRIDES / EXPOSES_ENDPOINT targets (specs/S5.28 part 3). */
final class Relationships {

    static final String IMPORT = "@import:";
    static final String TESTS = "@tests:";
    static final String OVERRIDES = "@overrides:";
    static final String ENDPOINT = "@endpoint:";

    private static final Pattern TEST_NAME = Pattern.compile("^(?:Test([A-Z]\\w*)|([A-Z]\\w*?)(?:FromSpecTest|FromSpecIT"
            + "|Tests|Test|IT))$");
    private static final Map<String, String> SPRING_VERBS = Map.of("GetMapping", "GET", "PostMapping", "POST",
            "PutMapping", "PUT", "DeleteMapping", "DELETE", "PatchMapping", "PATCH");
    private static final List<String> JAXRS_VERBS = List.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    private Relationships() {}

    /** The subject a test class is named after, only for a class under a test source path. */
    static String testSubject(String file, String typeName) {
        if (!TestPaths.isTest(file)) {
            return null;
        }
        var m = TEST_NAME.matcher(typeName);
        if (!m.matches()) {
            return null;
        }
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    /** Class-level route prefix: Spring {@code @RequestMapping} or JAX-RS {@code @Path}; "" when none. */
    static String classRoute(TypeDeclaration<?> type) {
        return annotation(type, "RequestMapping").or(() -> annotation(type, "Path")).map(Relationships::path)
                .orElse("");
    }

    static List<String> ofMethod(MethodDeclaration m, String prefix) {
        List<String> out = new ArrayList<>();
        if (m.getAnnotationByName("Override").isPresent()) {
            out.add(OVERRIDES + m.getNameAsString() + "/" + m.getParameters().size());
        }
        for (AnnotationExpr a : m.getAnnotations()) {
            String name = a.getName().getIdentifier();
            if (SPRING_VERBS.containsKey(name)) {
                out.add(ENDPOINT + SPRING_VERBS.get(name) + " " + join(prefix, path(a)));
            } else if (name.equals("RequestMapping")) {
                out.add(ENDPOINT + requestMethod(a) + " " + join(prefix, path(a)));
            } else if (JAXRS_VERBS.contains(name)) {
                out.add(ENDPOINT + name + " " + join(prefix, annotation(m, "Path").map(Relationships::path).orElse("")));
            }
        }
        return out;
    }

    static Symbol with(Symbol s, List<String> extra) {
        if (extra.isEmpty()) {
            return s;
        }
        List<String> targets = new ArrayList<>(s.callTargets());
        targets.addAll(extra);
        return new Symbol(s.id(), s.repo(), s.filePath(), s.language(), s.kind(), s.name(), s.symbolPath(),
                s.signature(), s.docFirstLine(), s.startLine(), s.endLine(), targets,
                Hashing.sha256(s.contentHash() + "|" + String.join(",", extra)));
    }

    private static Optional<AnnotationExpr> annotation(NodeWithAnnotations<?> n, String name) {
        return n.getAnnotations().stream().filter(a -> a.getName().getIdentifier().equals(name)).findFirst();
    }

    private static String path(AnnotationExpr a) {
        if (a instanceof SingleMemberAnnotationExpr s) {
            return firstString(s.getMemberValue());
        }
        if (a instanceof NormalAnnotationExpr n) {
            return n.getPairs().stream().filter(p -> p.getNameAsString().equals("value")
                    || p.getNameAsString().equals("path")).findFirst().map(p -> firstString(p.getValue())).orElse("");
        }
        return "";
    }

    private static String requestMethod(AnnotationExpr a) {
        if (a instanceof NormalAnnotationExpr n) {
            return n.getPairs().stream().filter(p -> p.getNameAsString().equals("method")).findFirst()
                    .map(p -> firstVerb(p.getValue())).orElse("ANY");
        }
        return "ANY";
    }

    private static String firstString(Expression e) {
        if (e instanceof StringLiteralExpr s) {
            return s.asString();
        }
        if (e instanceof ArrayInitializerExpr arr && !arr.getValues().isEmpty()) {
            return firstString(arr.getValues().get(0));
        }
        return "";
    }

    private static String firstVerb(Expression e) {
        if (e instanceof ArrayInitializerExpr arr && !arr.getValues().isEmpty()) {
            return firstVerb(arr.getValues().get(0));
        }
        return e instanceof FieldAccessExpr f ? f.getNameAsString() : e.toString();
    }

    private static String join(String prefix, String path) {
        String joined = ("/" + prefix + "/" + path).replaceAll("/+", "/");
        return joined.length() > 1 && joined.endsWith("/") ? joined.substring(0, joined.length() - 1) : joined;
    }
}
