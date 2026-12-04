package io.github.vedmider.dylext.domain.model;

/** Version of the derived index (symbols, ids, edges); bump on any extractor or resolution change. */
public final class IndexGeneration {

    /** 16: S5.28 part 3 relationship edges. 15: S5.28 on-demand import qualifiers. 14: S5.28 sidecar type references. 13: F-060 duplicate fan-outs rebuilt. 12: S5.26 receiver-less fan-out cap. 11: S5.26 declared-type receivers. 10: F-058 varargs in the symbolPath. 9: S2.13 IMPLEMENTS/EXTENDS edges. 8: S2.12 REFERENCES_TYPE edges (Java). 7: F-024/F-026 resolution, method references, PT-06 varargs. */
    public static final int CURRENT = 17;   // 17: repo_skipped_files (S5.35b)

    private IndexGeneration() {
    }
}
