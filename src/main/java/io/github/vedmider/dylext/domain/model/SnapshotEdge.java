package io.github.vedmider.dylext.domain.model;

/** One outgoing call edge as resolved when a snapshot was captured (specs/S2.5). */
public record SnapshotEdge(String srcId, String dstName, String kind, String dstId, Integer dstArity, String dstRecv,
                           String dstParamTypes, boolean ambiguous) {
}
