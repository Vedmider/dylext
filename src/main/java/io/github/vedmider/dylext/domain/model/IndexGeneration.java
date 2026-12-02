package io.github.vedmider.dylext.domain.model;

/** Version of the derived index (symbols, ids, edges); bump on any extractor or resolution change. */
public final class IndexGeneration {

    /** 8: S2.12 REFERENCES_TYPE edges (Java). 7: F-024/F-026 resolution, method references, PT-06 varargs. */
    public static final int CURRENT = 8;

    private IndexGeneration() {
    }
}
