package io.github.vedmider.dylext.domain.model;

/** A symbol as it was in one snapshot (specs/S2.4); immutable. */
public record SnapshotSymbol(String id, String repo, String filePath, String language, String kind, String name,
                             String symbolPath, String signature, String docFirstLine, int startLine, int endLine,
                             String contentHash, String skeletonText, int tokenCount) {
}
