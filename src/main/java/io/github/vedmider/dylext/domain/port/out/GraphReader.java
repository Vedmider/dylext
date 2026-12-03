package io.github.vedmider.dylext.domain.port.out;

import java.util.List;

/** The call-graph questions behind impact, answered from the live index or one snapshot (specs/S2.6b). */
public interface GraphReader {

    /** Snapshot id this reader answers from; null for the live (global) index. */
    String snapshotId();

    List<String> callersOf(String symbolId);

    List<String> testsFor(String symbolId);

    boolean hasAmbiguousCallers(String symbolId);

    List<String> symbolIdsInFile(String repo, String filePath);

    /** Distinct {@code impact_certainty} values of the edges bound to {@code symbolId} (specs/S2.8). */
    default java.util.List<String> incomingCertainties(String symbolId) {
        return java.util.List.of();
    }

    /** Resolved declared supertypes of a type (specs/S2.13). */
    default java.util.List<String> supertypesOf(String typeId) {
        return java.util.List.of();
    }

    /** Types declaring {@code typeId} as a supertype (specs/S2.13). */
    default java.util.List<String> subtypesOf(String typeId) {
        return java.util.List.of();
    }

    /** Everything above for many targets in one read (F-046); per-id lists keep the single-id order. */
    default Incoming incoming(java.util.List<String> symbolIds) {
        return Incoming.each(symbolIds, this::callersOf, this::testsFor, this::hasAmbiguousCallers,
                this::incomingCertainties);
    }

    record Incoming(java.util.Map<String, java.util.List<String>> callers,
                    java.util.Map<String, java.util.List<String>> tests,
                    java.util.Set<String> ambiguous,
                    java.util.Map<String, java.util.List<String>> certainties,
                    java.util.Map<String, java.util.List<String>> ambiguousCallers,
                    java.util.Map<String, java.util.List<String>> typeOnlyCallers,
                    java.util.Set<String> typeCertaintyOnly) {

        public Incoming(java.util.Map<String, java.util.List<String>> callers,
                        java.util.Map<String, java.util.List<String>> tests, java.util.Set<String> ambiguous,
                        java.util.Map<String, java.util.List<String>> certainties,
                        java.util.Map<String, java.util.List<String>> ambiguousCallers,
                        java.util.Map<String, java.util.List<String>> typeOnlyCallers) {
            this(callers, tests, ambiguous, certainties, ambiguousCallers, typeOnlyCallers, java.util.Set.of());
        }

        /** S5.28: true when the certainties of {@code id} come from type references only. */
        public boolean certaintyFromTypeRefsOnly(String id) {
            return typeCertaintyOnly.contains(id);
        }

        public Incoming(java.util.Map<String, java.util.List<String>> callers,
                        java.util.Map<String, java.util.List<String>> tests, java.util.Set<String> ambiguous,
                        java.util.Map<String, java.util.List<String>> certainties,
                        java.util.Map<String, java.util.List<String>> ambiguousCallers) {
            this(callers, tests, ambiguous, certainties, ambiguousCallers, java.util.Map.of());
        }

        /** S5.28: callers whose only edges to {@code id} are type references (a type_ref row, potential). */
        public java.util.List<String> typeOnlyCallersOf(String id) {
            return typeOnlyCallers.getOrDefault(id, java.util.List.of());
        }

        public Incoming(java.util.Map<String, java.util.List<String>> callers,
                        java.util.Map<String, java.util.List<String>> tests, java.util.Set<String> ambiguous,
                        java.util.Map<String, java.util.List<String>> certainties) {
            this(callers, tests, ambiguous, certainties, java.util.Map.of());
        }

        /** S5.14: callers whose edge to {@code id} is an ambiguous fan-out. */
        public java.util.List<String> ambiguousCallersOf(String id) {
            return ambiguousCallers.getOrDefault(id, java.util.List.of());
        }

        public java.util.List<String> callersOf(String id) {
            return callers.getOrDefault(id, java.util.List.of());
        }

        public java.util.List<String> testsFor(String id) {
            return tests.getOrDefault(id, java.util.List.of());
        }

        public java.util.List<String> certaintiesOf(String id) {
            return certainties.getOrDefault(id, java.util.List.of());
        }

        public static Incoming each(java.util.List<String> ids,
                                    java.util.function.Function<String, java.util.List<String>> callers,
                                    java.util.function.Function<String, java.util.List<String>> tests,
                                    java.util.function.Predicate<String> ambiguous,
                                    java.util.function.Function<String, java.util.List<String>> certainties) {
            java.util.Map<String, java.util.List<String>> c = new java.util.HashMap<>();
            java.util.Map<String, java.util.List<String>> t = new java.util.HashMap<>();
            java.util.Map<String, java.util.List<String>> k = new java.util.HashMap<>();
            java.util.Set<String> a = new java.util.HashSet<>();
            for (String id : ids) {
                c.put(id, callers.apply(id));
                t.put(id, tests.apply(id));
                k.put(id, certainties.apply(id));
                if (ambiguous.test(id)) {
                    a.add(id);
                }
            }
            return new Incoming(c, t, a, k);
        }

        /**
         * Builds from rows (dst, src, srcIsTest, ambiguous, certainty[, edgeKind]) already ordered by (dst, src).
         * S5.28: type-reference certainties count only when a target has no other incoming edge.
         */
        public static Incoming fromRows(java.util.List<Object[]> rows) {
            java.util.Map<String, java.util.LinkedHashSet<String>> c = new java.util.HashMap<>();
            java.util.Map<String, java.util.LinkedHashSet<String>> t = new java.util.HashMap<>();
            java.util.Map<String, java.util.LinkedHashSet<String>> k = new java.util.HashMap<>();
            java.util.Map<String, java.util.LinkedHashSet<String>> typeK = new java.util.HashMap<>();
            java.util.Set<String> a = new java.util.HashSet<>();
            java.util.Map<String, java.util.LinkedHashSet<String>> amb = new java.util.HashMap<>();
            java.util.Map<String, java.util.LinkedHashMap<String, Boolean>> onlyType = new java.util.HashMap<>();
            for (Object[] r : rows) {
                String dst = (String) r[0];
                boolean typeRef = r.length > 5 && "references_type".equals(r[5]);
                onlyType.computeIfAbsent(dst, x -> new java.util.LinkedHashMap<>())
                        .merge((String) r[1], typeRef, Boolean::logicalAnd);
                if (typeRef) {
                    c.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add((String) r[1]);
                    if (Boolean.TRUE.equals(r[2])) {
                        t.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add((String) r[1]);
                    }
                    if (r[4] != null) {
                        typeK.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add((String) r[4]);
                    }
                    continue;
                }
                c.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add((String) r[1]);
                if (Boolean.TRUE.equals(r[2])) {
                    t.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add((String) r[1]);
                }
                if (Boolean.TRUE.equals(r[3])) {
                    a.add(dst);
                    amb.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add((String) r[1]);
                }
                if (r[4] != null) {
                    k.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add((String) r[4]);
                }
            }
            java.util.Set<String> fromTypes = new java.util.HashSet<>();
            typeK.forEach((dst, v) -> {
                if (!k.containsKey(dst)) {
                    k.put(dst, v);
                    fromTypes.add(dst);
                }
            });
            java.util.Map<String, java.util.LinkedHashSet<String>> typeOnly = new java.util.HashMap<>();
            onlyType.forEach((dst, srcs) -> srcs.forEach((src, only) -> {
                if (only) {
                    typeOnly.computeIfAbsent(dst, x -> new java.util.LinkedHashSet<>()).add(src);
                }
            }));
            return new Incoming(lists(c), lists(t), a, lists(k), lists(amb), lists(typeOnly), fromTypes);
        }

        private static java.util.Map<String, java.util.List<String>> lists(
                java.util.Map<String, java.util.LinkedHashSet<String>> m) {
            java.util.Map<String, java.util.List<String>> out = new java.util.HashMap<>();
            m.forEach((key, v) -> out.put(key, v.stream().sorted().toList()));   // Java order, not DB collation
            return out;
        }
    }
}
