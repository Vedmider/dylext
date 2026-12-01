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
}
