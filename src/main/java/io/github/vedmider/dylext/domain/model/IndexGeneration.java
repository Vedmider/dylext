package io.github.vedmider.dylext.domain.model;

/** Version of the derived index (symbols, ids, edges); bump on any extractor or resolution change. */
public final class IndexGeneration {

    /** 10: F-058 varargs in the symbolPath. 9: S2.13 IMPLEMENTS/EXTENDS edges. 8: S2.12 REFERENCES_TYPE edges (Java). 7: F-024/F-026 resolution, method references, PT-06 varargs. */
    public static final int CURRENT = 10;

    private IndexGeneration() {
    }
}
