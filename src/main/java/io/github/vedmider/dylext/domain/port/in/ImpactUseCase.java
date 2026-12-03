package io.github.vedmider.dylext.domain.port.in;

import java.util.List;

/** Inbound port: structural blast radius of a symbol — who calls it and which tests cover it. */
public interface ImpactUseCase {

    /** @param limit max callers to return (after ranking); <= 0 means unlimited. */
    Impact impactOf(String symbolId, int limit);

    /** Worst impact_certainty of the edges into the symbol (and its members, for a type); null when none. */
    default String worstIncomingCertainty(String symbolId, io.github.vedmider.dylext.domain.port.out.GraphReader graph) {
        return null;
    }

    /** True when an edge into the symbol (or its members, for a type) awaits a deferred re-resolve (specs/S2.10). */
    default boolean pendingReopen(String symbolId) {
        return false;
    }

    /** S5.28: callers whose only edges to the symbol (for a type: to it and its members) are type references. */
    default List<String> typeOnlyCallers(String symbolId,
                                         io.github.vedmider.dylext.domain.port.out.GraphReader graphOrNull) {
        return List.of();
    }

    /** S5.14: callers with an ambiguous edge to the symbol (for a type: to its members). */
    default List<String> ambiguousCallers(String symbolId,
                                          io.github.vedmider.dylext.domain.port.out.GraphReader graphOrNull) {
        return List.of();
    }

    /** Same, with the call graph read through {@code graph} (live index or a snapshot). */
    default Impact impactOf(String symbolId, int limit, io.github.vedmider.dylext.domain.port.out.GraphReader graph) {
        return impactOf(symbolId, limit);
    }

    /** For workflow tools (F-046): same result, but not a served {@code impact_of} - no ledger entry, no file reads. */
    default Impact workflowImpact(String symbolId, int limit,
                                  io.github.vedmider.dylext.domain.port.out.GraphReader graphOrNull) {
        return graphOrNull == null ? impactOf(symbolId, limit) : impactOf(symbolId, limit, graphOrNull);
    }

    default Impact impactOf(String symbolId) {
        return impactOf(symbolId, 0);
    }

    record Impact(String symbolId, List<String> callers, List<String> tests, boolean ambiguousOverload,
                  @com.fasterxml.jackson.annotation.JsonInclude(
                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                  String capabilityNote,
                  @com.fasterxml.jackson.annotation.JsonInclude(
                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                  List<SignalRank> signalRanking,
                  @com.fasterxml.jackson.annotation.JsonInclude(
                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
                  boolean truncated,
                  @com.fasterxml.jackson.annotation.JsonInclude(
                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
                  int totalCallers,
                  @com.fasterxml.jackson.annotation.JsonInclude(
                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                  List<String> viaInterface) {
        public Impact {
            viaInterface = viaInterface == null ? List.of() : List.copyOf(viaInterface);
        }

        public Impact(String symbolId, List<String> callers, List<String> tests, boolean ambiguousOverload,
                      String capabilityNote, List<SignalRank> signalRanking, boolean truncated, int totalCallers) {
            this(symbolId, callers, tests, ambiguousOverload, capabilityNote, signalRanking, truncated, totalCallers,
                    List.of());
        }

        /** Same impact with users that reach the type only through a supertype (specs/S2.13). */
        public Impact withViaInterface(List<String> via) {
            return new Impact(symbolId, callers, tests, ambiguousOverload, capabilityNote, signalRanking, truncated,
                    totalCallers, via);
        }

        public Impact(String symbolId, List<String> callers, List<String> tests) {
            this(symbolId, callers, tests, false, null, null, false, 0);
        }

        public Impact(String symbolId, List<String> callers, List<String> tests, boolean ambiguousOverload) {
            this(symbolId, callers, tests, ambiguousOverload, null, null, false, 0);
        }

        public Impact(String symbolId, List<String> callers, List<String> tests, boolean ambiguousOverload,
                      String capabilityNote) {
            this(symbolId, callers, tests, ambiguousOverload, capabilityNote, null, false, 0);
        }

        public Impact(String symbolId, List<String> callers, List<String> tests, boolean ambiguousOverload,
                      String capabilityNote, List<SignalRank> signalRanking) {
            this(symbolId, callers, tests, ambiguousOverload, capabilityNote, signalRanking, false, 0);
        }
    }

    /** A caller id and its runtime-signal weight; present only when signals rank the result. */
    record SignalRank(String id, double weight) {
    }
}
