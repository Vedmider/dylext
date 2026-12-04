package io.github.vedmider.dylext.domain.model;

/** A directed call-graph edge. {@code dstId} is null until resolved from {@code dstName} (+ arity/recv/types). */
public record CodeEdge(String repo, String srcId, String dstId, String dstName, String kind,
                       Integer dstArity, String dstRecv, String dstParamTypes) {

    public static CodeEdge call(String repo, String srcId, String dstName) {
        return new CodeEdge(repo, srcId, null, dstName, "calls", null, null, null);
    }

    /** Call edge carrying the call-site arg count and (optional) static receiver type for precise resolution. */
    public static CodeEdge call(String repo, String srcId, String dstName, Integer dstArity, String dstRecv) {
        return new CodeEdge(repo, srcId, null, dstName, "calls", dstArity, dstRecv, null);
    }

    /** Call edge also carrying inferred call-site param types (CSV of simple type names) for overload resolution. */
    public static CodeEdge call(String repo, String srcId, String dstName, Integer dstArity, String dstRecv,
                                String dstParamTypes) {
        return new CodeEdge(repo, srcId, null, dstName, "calls", dstArity, dstRecv, dstParamTypes);
    }

    /** A declaration's use of a type (field/param/local/return/generic); {@code dstRecv} is the package or "*". */
    public static CodeEdge typeReference(String repo, String srcId, String typeName, String qualifier) {
        return new CodeEdge(repo, srcId, null, typeName, REFERENCES_TYPE, null, qualifier, null);
    }

    public static final String REFERENCES_TYPE = "references_type";

    /** A declared {@code extends}/{@code implements}; {@code dstRecv} is the package or "*" (specs/S2.13). */
    public static CodeEdge supertype(String repo, String srcId, String typeName, String qualifier) {
        return new CodeEdge(repo, srcId, null, typeName, SUPERTYPE, null, qualifier, null);
    }

    public static final String SUPERTYPE = "supertype";

    public static final String IMPORTS = "imports";
    public static final String TESTS = "tests";
    public static final String OVERRIDES = "overrides";
    public static final String EXPOSES_ENDPOINT = "exposes_endpoint";

    /** Kinds that are not call-graph edges: callers, callees and incoming reads ignore them (specs/S5.28 part 3). */
    public static final java.util.Set<String> RELATIONSHIP_KINDS = java.util.Set.of(IMPORTS, TESTS, OVERRIDES,
            EXPOSES_ENDPOINT);

    /** A relationship target: {@code qualifier} is the package (or "*"), {@code arity} only for overrides. */
    public static CodeEdge relationship(String repo, String srcId, String kind, String name, String qualifier,
                                        Integer arity) {
        return new CodeEdge(repo, srcId, null, name, kind, arity, qualifier, null);
    }
}
