package io.github.vedmider.dylext.adapter.out.parser;

import io.github.vedmider.dylext.domain.model.Hashing;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Extractive Java skeletons via JavaParser. Emits names + signatures + imports + call targets so
 * functional intent is inferable without the bodies. Malformed source degrades to a MODULE symbol.
 */
@Component
public class JavaSkeletonExtractor implements io.github.vedmider.dylext.domain.port.out.SkeletonExtractor {

    // JavaParser is not thread-safe; give each thread its own so concurrent index/sync can't corrupt it.
    private final ThreadLocal<JavaParser> parser = ThreadLocal.withInitial(() -> new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)));

    @Override
    public String language() {
        return "java";
    }

    @Override
    public io.github.vedmider.dylext.domain.model.CapabilityTier tier() {
        return io.github.vedmider.dylext.domain.model.CapabilityTier.T3_TYPED;
    }

    @Override
    public List<Symbol> extract(String repo, String filePath, String source) {
        String hash = Hashing.sha256(source);
        int lineCount = (int) source.lines().count();
        CompilationUnit cu;
        try {
            ParseResult<CompilationUnit> result = parser.get().parse(source);
            if (!result.isSuccessful() || result.getResult().isEmpty()) {
                return List.of(moduleSymbol(repo, filePath, hash, 1, Math.max(1, lineCount),
                        Symbol.UNPARSED_PREFIX + " (" + lineCount + " lines)", List.of()));
            }
            cu = result.getResult().get();
        } catch (RuntimeException parseFailure) {
            return List.of(moduleSymbol(repo, filePath, hash, 1, Math.max(1, lineCount),
                    Symbol.UNPARSED_PREFIX + " (" + lineCount + " lines)", List.of()));
        }

        List<Symbol> out = new ArrayList<>();
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        List<String> imports = cu.getImports().stream().map(i -> i.getNameAsString()).toList();

        java.util.Map<String, String> singleImports = new java.util.HashMap<>();
        List<String> onDemandPkgs = new ArrayList<>();
        for (var imp : cu.getImports()) {
            if (imp.isAsterisk() && !imp.isStatic()) {
                onDemandPkgs.add(imp.getNameAsString());
            } else if (!imp.isAsterisk() && !imp.isStatic()) {
                String q = imp.getNameAsString();
                int dot = q.lastIndexOf('.');
                singleImports.put(q.substring(dot + 1), dot > 0 ? q.substring(0, dot) : "*");
            }
        }
        List<String> typeLines = new ArrayList<>();
        for (TypeDeclaration<?> type : cu.getTypes()) {
            typeLines.add(typeHeader(type));
            collectType(repo, filePath, pkg, type, out,
                    new TypeScope(pkg, singleImports, String.join("|", onDemandPkgs)));
        }

        String moduleSkeleton = moduleSkeletonText(pkg, imports, typeLines);
        List<String> moduleTargets = new ArrayList<>(imports);
        cu.getImports().stream().filter(i -> !i.isAsterisk() && !i.isStatic()).map(i -> i.getNameAsString())
                .filter(q -> q.lastIndexOf('.') > 0 && Character.isUpperCase(q.charAt(q.lastIndexOf('.') + 1)))
                .forEach(q -> moduleTargets.add(Relationships.IMPORT + q));
        out.add(0, moduleSymbol(repo, filePath, hash, 1, Math.max(1, lineCount), moduleSkeleton, moduleTargets));
        return out;
    }

    private void collectType(String repo, String file, String pkg, TypeDeclaration<?> type,
                             List<Symbol> out, TypeScope scope) {
        String typeName = type.getNameAsString();
        String typePath = pkg.isEmpty() ? typeName : pkg + "." + typeName;
        Symbol typeSymbol = symbol(repo, file, typePath, type, kindOf(type), typeName, typeHeader(type), null, scope);
        List<String> supers = new ArrayList<>(supertypes(type, scope));
        String subject = Relationships.testSubject(file, typeName);
        if (subject != null) {
            supers.add(Relationships.TESTS + (pkg.isEmpty() ? "*" : pkg) + "." + subject);
        }
        String routePrefix = Relationships.classRoute(type);
        out.add(supers.isEmpty() ? typeSymbol : new Symbol(typeSymbol.id(), repo, file, "java", typeSymbol.kind(),
                typeName, typePath, typeSymbol.signature(), typeSymbol.docFirstLine(), typeSymbol.startLine(),
                typeSymbol.endLine(), supers, Hashing.sha256(typeSymbol.contentHash() + "|" + String.join(",", supers))));
        TypeScope inner = scope.declaring(typeName);

        type.getMembers().forEach(member -> {
            if (member instanceof MethodDeclaration m) {
                out.add(Relationships.with(symbol(repo, file, typePath + "#" + m.getNameAsString() + paramDescriptor(m),
                        m, SymbolKind.METHOD, m.getNameAsString(), signatureOf(m), m, inner),
                        Relationships.ofMethod(m, routePrefix)));
            } else if (member instanceof ConstructorDeclaration c) {
                out.add(symbol(repo, file, typePath + "#" + c.getNameAsString() + paramDescriptor(c), c,
                        SymbolKind.CONSTRUCTOR, c.getNameAsString(), signatureOf(c), c, inner));
            } else if (member instanceof FieldDeclaration f) {
                for (VariableDeclarator v : f.getVariables()) {
                    out.add(symbol(repo, file, typePath + "#" + v.getNameAsString(), f,
                            SymbolKind.FIELD, v.getNameAsString(), fieldSignature(f, v), f, inner));
                }
            } else if (member instanceof TypeDeclaration<?> nested) {
                collectType(repo, file, typePath, nested, out, inner);
            }
        });
    }

    private static final Set<String> JDK_NAMES = Set.of("String", "Object", "Integer", "Long", "Short", "Byte",
            "Double", "Float", "Boolean", "Character", "Void", "Number", "List", "Map", "Set", "Collection",
            "Optional", "Iterable", "Stream", "Exception", "RuntimeException", "Throwable", "Class");

    /** The import/package context a type reference is qualified with (specs/S2.12). */
    private record TypeScope(String pkg, java.util.Map<String, String> imports, String onDemand,
                             Set<String> declaring) {
        TypeScope(String pkg, java.util.Map<String, String> imports, String onDemand) {
            this(pkg, imports, onDemand, Set.of());
        }

        TypeScope declaring(String typeName) {
            Set<String> names = new java.util.HashSet<>(declaring);
            names.add(typeName);
            return new TypeScope(pkg, imports, onDemand, names);
        }

        String qualifier(com.github.javaparser.ast.type.ClassOrInterfaceType t) {
            String name = t.getNameAsString();
            if (t.getScope().isPresent()) {
                return "*";
            }
            if (imports.containsKey(name)) {
                return imports.get(name);
            }
            if (pkg.isEmpty()) {
                return "*";
            }
            // S5.28: own package first, then the on-demand packages: "own|p1|p2" (resolved in that order)
            return onDemand.isEmpty() ? pkg : pkg + "|" + onDemand;
        }
    }

    /** {@code extends}/{@code implements} as {@code <:qualifier.Name} targets (specs/S2.13). */
    private static List<String> supertypes(TypeDeclaration<?> type, TypeScope scope) {
        List<com.github.javaparser.ast.type.ClassOrInterfaceType> declared = new ArrayList<>();
        if (type instanceof com.github.javaparser.ast.body.ClassOrInterfaceDeclaration c) {
            declared.addAll(c.getExtendedTypes());
            declared.addAll(c.getImplementedTypes());
        } else if (type instanceof com.github.javaparser.ast.nodeTypes.NodeWithImplements<?> n) {
            declared.addAll(n.getImplementedTypes());
        }
        return declared.stream().map(t -> "<:" + scope.qualifier(t) + "." + t.getNameAsString()).distinct().toList();
    }

    private static List<String> typeReferences(com.github.javaparser.ast.Node node, TypeScope scope) {
        Set<String> refs = new LinkedHashSet<>();
        for (var t : node.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType.class)) {
            if (t.getParentNode().filter(p -> p instanceof com.github.javaparser.ast.type.ClassOrInterfaceType o
                    && o.getScope().filter(s -> s == t).isPresent()).isPresent()) {
                continue;   // "Outer" of Outer.Inner is a qualifier, not a separate use
            }
            String name = t.getNameAsString();
            if (name.length() == 1 || JDK_NAMES.contains(name) || scope.declaring().contains(name)
                    || !Character.isUpperCase(name.charAt(0))) {
                continue;
            }
            refs.add("^" + scope.qualifier(t) + "." + name);
        }
        return new ArrayList<>(refs);
    }

    /** Parameter-type list, e.g. "(String,int)", so overloaded methods/constructors get a unique symbolPath. */
    private static String paramDescriptor(com.github.javaparser.ast.nodeTypes.NodeWithParameters<?> n) {
        return "(" + n.getParameters().stream()
                .map(p -> p.getType().asString() + (p.isVarArgs() ? "..." : ""))
                .collect(java.util.stream.Collectors.joining(",")) + ")";
    }

    private Symbol symbol(String repo, String file, String symbolPath,
                          com.github.javaparser.ast.Node node, SymbolKind kind, String name,
                          String signature, com.github.javaparser.ast.Node bodyNode, TypeScope scope) {
        int start = node.getBegin().map(p -> p.line).orElse(1);
        int end = node.getEnd().map(p -> p.line).orElse(start);
        String doc = firstDocLine(node);
        List<String> calls = bodyNode == null ? List.of() : callTargets(bodyNode, scope);
        if (bodyNode != null) {
            calls = new ArrayList<>(calls);
            calls.addAll(typeReferences(bodyNode, scope));
        }
        String hash = Hashing.sha256(signature + "|" + doc + "|" + String.join(",", calls));
        return new Symbol(Symbol.idOf(repo, file, symbolPath), repo, file, "java", kind, name,
                symbolPath, signature, doc, start, end, calls, hash);
    }

    private Symbol moduleSymbol(String repo, String file, String hash, int start, int end,
                                String skeleton, List<String> imports) {
        return new Symbol(Symbol.idOf(repo, file, "<module>"), repo, file, "java", SymbolKind.MODULE,
                moduleName(file), "<module>", skeleton, "", start, end, imports, hash);
    }

    private static String moduleName(String file) {
        int slash = file.lastIndexOf('/');
        return slash >= 0 ? file.substring(slash + 1) : file;
    }

    private static String moduleSkeletonText(String pkg, List<String> imports, List<String> typeLines) {
        StringBuilder sb = new StringBuilder();
        if (!pkg.isEmpty()) {
            sb.append("package ").append(pkg).append(";\n");
        }
        imports.forEach(i -> sb.append("import ").append(i).append(";\n"));
        if (!imports.isEmpty()) {
            sb.append('\n');
        }
        typeLines.forEach(t -> sb.append(t).append('\n'));
        return sb.toString().stripTrailing();
    }

    private static String typeHeader(TypeDeclaration<?> type) {
        String kw = switch (kindOf(type)) {
            case INTERFACE -> "interface";
            case ENUM -> "enum";
            case RECORD -> "record";
            default -> "class";
        };
        return type.getModifiers().stream().map(m -> m.getKeyword().asString() + " ").reduce("", String::concat)
                + kw + " " + type.getNameAsString();
    }

    private static SymbolKind kindOf(TypeDeclaration<?> type) {
        String n = type.getClass().getSimpleName();
        if (n.contains("Enum")) {
            return SymbolKind.ENUM;
        }
        if (n.contains("Record")) {
            return SymbolKind.RECORD;
        }
        if (n.contains("Annotation")) {
            return SymbolKind.INTERFACE;
        }
        if (type.isClassOrInterfaceDeclaration()
                && type.asClassOrInterfaceDeclaration().isInterface()) {
            return SymbolKind.INTERFACE;
        }
        return SymbolKind.CLASS;
    }

    private static String signatureOf(CallableDeclaration<?> c) {
        String mods = c.getModifiers().stream().map(m -> m.getKeyword().asString() + " ")
                .reduce("", String::concat);
        String ret = c instanceof MethodDeclaration m ? m.getType().asString() + " " : "";
        String params = c.getParameters().stream()
                .map(p -> p.getType().asString() + (p.isVarArgs() ? "..." : "") + " " + p.getNameAsString())
                .reduce((a, b) -> a + ", " + b).orElse("");
        return (mods + ret + c.getNameAsString() + "(" + params + ")").strip();
    }

    private static String fieldSignature(FieldDeclaration f, VariableDeclarator v) {
        String mods = f.getModifiers().stream().map(m -> m.getKeyword().asString() + " ")
                .reduce("", String::concat);
        return (mods + v.getType().asString() + " " + v.getNameAsString()).strip();
    }

    private static String firstDocLine(com.github.javaparser.ast.Node node) {
        return node.getComment()
                .map(Comment::getContent)
                .map(JavaSkeletonExtractor::firstMeaningfulLine)
                .orElse("");
    }

    private static String firstMeaningfulLine(String content) {
        for (String raw : content.split("\n")) {
            String line = raw.strip().replaceFirst("^\\*+", "").strip();
            if (!line.isEmpty() && !line.equals("/")) {
                return line;
            }
        }
        return "";
    }

    // "Type." for a type scope (List.of, java.util.Map.of), "this." for an unqualified/this call, "" for variables.
    private static String typeReceiver(MethodCallExpr call) {
        if (call.getScope().isEmpty() || call.getScope().get() instanceof com.github.javaparser.ast.expr.ThisExpr) {
            return "this.";
        }
        String name = call.getScope().map(scope -> scope instanceof com.github.javaparser.ast.expr.NameExpr n
                ? n.getNameAsString()
                : scope instanceof com.github.javaparser.ast.expr.FieldAccessExpr f ? f.getNameAsString() : null)
                .orElse(null);
        boolean typeLike = name != null && Character.isUpperCase(name.charAt(0))
                && !name.equals(name.toUpperCase(java.util.Locale.ROOT));
        return typeLike ? name + "." : "";
    }

    // Arity is unknown for a reference (Fmt::shout); Type::new targets the type's constructor.
    private static String methodReferenceTarget(com.github.javaparser.ast.expr.MethodReferenceExpr ref) {
        String scope = ref.getScope() instanceof com.github.javaparser.ast.expr.TypeExpr t
                ? t.getType().asString().replaceAll("<.*>", "")
                : null;
        String simple = scope == null ? null : scope.substring(scope.lastIndexOf('.') + 1);
        if ("new".equals(ref.getIdentifier())) {
            return simple == null ? "new" : simple;
        }
        boolean typeLike = simple != null && Character.isUpperCase(simple.charAt(0))
                && !simple.equals(simple.toUpperCase(java.util.Locale.ROOT));
        return (typeLike ? simple + "." : "") + ref.getIdentifier();
    }

    private static List<String> callTargets(com.github.javaparser.ast.Node node, TypeScope scope) {
        Set<String> targets = new LinkedHashSet<>();
        node.findAll(MethodCallExpr.class).forEach(call ->
                targets.add(receiver(call, scope) + call.getNameAsString() + "/" + call.getArguments().size()
                        + inferredParamTypes(call.getArguments())));
        node.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr.class).forEach(ref ->
                targets.add(methodReferenceTarget(ref)));
        node.findAll(ObjectCreationExpr.class).forEach(call ->
                targets.add(call.getType().getNameAsString() + "/" + call.getArguments().size()
                        + inferredParamTypes(call.getArguments())));
        return new ArrayList<>(targets);
    }

    // S5.26: "Type~." when the scope is a variable with a declared type; else the lexical receiver.
    private static String receiver(MethodCallExpr call, TypeScope scope) {
        com.github.javaparser.ast.expr.Expression s = call.getScope().orElse(null);
        String var = s instanceof com.github.javaparser.ast.expr.NameExpr n ? n.getNameAsString()
                : s instanceof com.github.javaparser.ast.expr.FieldAccessExpr f
                        && f.getScope() instanceof com.github.javaparser.ast.expr.ThisExpr ? f.getNameAsString() : null;
        if (var != null) {
            com.github.javaparser.ast.type.Type t = declaredType(call, var, !(s instanceof com.github.javaparser.ast.expr.NameExpr));
            String rendered = t == null ? null : renderReceiver(t, call, scope);
            if (rendered != null) {
                return rendered + "~.";
            }
            if (t != null) {
                return "";
            }
        }
        return typeReceiver(call);
    }

    private static String renderReceiver(com.github.javaparser.ast.type.Type t, com.github.javaparser.ast.Node at,
                                         TypeScope scope) {
        if (t.isArrayType()) {
            return "Object";
        }
        if (!t.isClassOrInterfaceType()) {
            return null;
        }
        String name = t.asClassOrInterfaceType().getNameAsString();
        if (typeParameters(at).contains(name)) {
            return null;
        }
        String q = scope.imports().get(name);
        return q != null && !q.equals("*") && t.asClassOrInterfaceType().getScope().isEmpty() ? q + "." + name : name;
    }

    private static Set<String> typeParameters(com.github.javaparser.ast.Node at) {
        Set<String> names = new java.util.HashSet<>();
        for (com.github.javaparser.ast.Node n = at; n != null; n = n.getParentNode().orElse(null)) {
            if (n instanceof com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters<?> g) {
                g.getTypeParameters().forEach(tp -> names.add(tp.getNameAsString()));
            }
        }
        return names;
    }

    // Innermost first: locals declared before the use, then parameters, per enclosing callable; then fields.
    private static com.github.javaparser.ast.type.Type declaredType(com.github.javaparser.ast.Node use, String name,
                                                                     boolean fieldOnly) {
        int useLine = use.getBegin().map(p -> p.line).orElse(Integer.MAX_VALUE);
        int useCol = use.getBegin().map(p -> p.column).orElse(Integer.MAX_VALUE);
        for (com.github.javaparser.ast.Node n = use.getParentNode().orElse(null); n != null;
             n = n.getParentNode().orElse(null)) {
            if (!fieldOnly) {
                if (n instanceof com.github.javaparser.ast.stmt.BlockStmt
                        || n instanceof com.github.javaparser.ast.stmt.ForStmt
                        || n instanceof com.github.javaparser.ast.stmt.ForEachStmt
                        || n instanceof com.github.javaparser.ast.stmt.TryStmt) {
                    VariableDeclarator best = null;
                    for (com.github.javaparser.ast.Node child : n.getChildNodes()) {
                        for (VariableDeclarator v : child.findAll(VariableDeclarator.class)) {
                            if (!v.getNameAsString().equals(name) || insideNestedType(v, n)
                                    || !(v.getParentNode().orElse(null) instanceof com.github.javaparser.ast.expr.VariableDeclarationExpr)) {
                                continue;
                            }
                            var b = v.getBegin().orElse(null);
                            if (b != null && (b.line < useLine || (b.line == useLine && b.column < useCol))
                                    && enclosesUse(v, n, use)) {
                                best = v;
                            }
                        }
                    }
                    if (best != null) {
                        return best.getType();
                    }
                }
                if (n instanceof com.github.javaparser.ast.stmt.CatchClause c
                        && c.getParameter().getNameAsString().equals(name)) {
                    return c.getParameter().getType().isUnionType() ? null : c.getParameter().getType();
                }
                if (n instanceof com.github.javaparser.ast.nodeTypes.NodeWithParameters<?> p) {
                    for (com.github.javaparser.ast.body.Parameter param : p.getParameters()) {
                        if (param.getNameAsString().equals(name)) {
                            return param.getType().isUnknownType() ? new com.github.javaparser.ast.type.VarType()
                                    : param.isVarArgs() ? new com.github.javaparser.ast.type.ArrayType(param.getType())
                                    : param.getType();
                        }
                    }
                }
            }
            if (n instanceof TypeDeclaration<?> type) {
                var f = type.getFieldByName(name);
                if (f.isPresent()) {
                    return f.get().getVariables().stream().filter(v -> v.getNameAsString().equals(name))
                            .findFirst().map(VariableDeclarator::getType).orElse(null);
                }
            }
            if (n instanceof ObjectCreationExpr anon && anon.getAnonymousClassBody().isPresent()) {
                return null;   // inherited fields of an anonymous class are unknown here
            }
        }
        return null;
    }

    // A declaration in a sibling block does not reach the use; one in the same or an enclosing child does.
    private static boolean enclosesUse(com.github.javaparser.ast.Node decl, com.github.javaparser.ast.Node container,
                                       com.github.javaparser.ast.Node use) {
        com.github.javaparser.ast.Node scope = decl.getParentNode().orElse(null);
        while (scope != null && scope != container && !(scope instanceof com.github.javaparser.ast.stmt.BlockStmt)) {
            scope = scope.getParentNode().orElse(null);
        }
        if (scope == null || scope == container) {
            return true;
        }
        for (com.github.javaparser.ast.Node u = use; u != null; u = u.getParentNode().orElse(null)) {
            if (u == scope) {
                return true;
            }
        }
        return false;
    }

    private static boolean insideNestedType(com.github.javaparser.ast.Node v, com.github.javaparser.ast.Node container) {
        for (com.github.javaparser.ast.Node n = v.getParentNode().orElse(null); n != null && n != container;
             n = n.getParentNode().orElse(null)) {
            if (n instanceof TypeDeclaration<?> || n instanceof com.github.javaparser.ast.expr.LambdaExpr
                    || (n instanceof ObjectCreationExpr o && o.getAnonymousClassBody().isPresent())) {
                return true;
            }
        }
        return false;
    }

    /**
     * "#T1,T2" when every argument's type is syntactically obvious (literals / {@code new Type(...)} /
     * {@code Type.class}); empty string otherwise. No full type solver — opportunistic overload hints.
     */
    private static String inferredParamTypes(
            com.github.javaparser.ast.NodeList<com.github.javaparser.ast.expr.Expression> args) {
        if (args.isEmpty()) {
            return "";
        }
        List<String> types = new ArrayList<>();
        for (com.github.javaparser.ast.expr.Expression arg : args) {
            String t = literalType(arg);
            if (t == null && arg.isNameExpr()) {
                com.github.javaparser.ast.type.Type d = declaredType(arg, arg.asNameExpr().getNameAsString(), false);
                t = d == null || d.isVarType() || d.isUnknownType() || typeParameters(arg).contains(d.asString())
                        ? null : d.asString();
            }
            if (t == null) {
                return "";   // one un-inferable arg -> no type hint at all
            }
            types.add(t);
        }
        return "#" + String.join(",", types);
    }

    private static String literalType(com.github.javaparser.ast.expr.Expression arg) {
        if (arg.isStringLiteralExpr()) {
            return "String";
        }
        if (arg.isIntegerLiteralExpr()) {
            return "int";
        }
        if (arg.isLongLiteralExpr()) {
            return "long";
        }
        if (arg.isDoubleLiteralExpr()) {
            return "double";
        }
        if (arg.isBooleanLiteralExpr()) {
            return "boolean";
        }
        if (arg.isCharLiteralExpr()) {
            return "char";
        }
        if (arg.isClassExpr()) {
            return "Class";
        }
        if (arg.isObjectCreationExpr()) {
            return arg.asObjectCreationExpr().getType().getNameAsString();
        }
        return null;
    }
}
