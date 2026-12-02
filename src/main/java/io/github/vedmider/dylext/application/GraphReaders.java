package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.GraphReader;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.util.List;

/** The two {@link GraphReader}s: the live index and one snapshot (specs/S2.6b). */
public final class GraphReaders {

    private GraphReaders() {}

    public static GraphReader global(DigestStore store) {
        return new GraphReader() {
            @Override
            public String snapshotId() {
                return null;
            }

            @Override
            public List<String> callersOf(String symbolId) {
                return store.callersOf(symbolId);
            }

            @Override
            public List<String> testsFor(String symbolId) {
                return store.testsFor(symbolId);
            }

            @Override
            public boolean hasAmbiguousCallers(String symbolId) {
                return store.hasAmbiguousCallers(symbolId);
            }

            @Override
            public List<String> symbolIdsInFile(String repo, String filePath) {
                return store.symbolsInFile(repo, filePath).stream().map(Symbol::id).toList();
            }

            @Override
            public List<String> incomingCertainties(String symbolId) {
                return store.incomingCertainties(symbolId);
            }

            @Override
            public Incoming incoming(List<String> symbolIds) {
                return store.incoming(symbolIds);
            }

            @Override
            public List<String> supertypesOf(String typeId) {
                return store.supertypesOf(typeId);
            }

            @Override
            public List<String> subtypesOf(String typeId) {
                return store.subtypesOf(typeId);
            }
        };
    }

    public static GraphReader snapshot(SnapshotStore snapshots, String snapshotId) {
        return new GraphReader() {
            @Override
            public String snapshotId() {
                return snapshotId;
            }

            @Override
            public List<String> callersOf(String symbolId) {
                return snapshots.callersOf(snapshotId, symbolId);
            }

            @Override
            public List<String> testsFor(String symbolId) {
                return snapshots.testsFor(snapshotId, symbolId);
            }

            @Override
            public boolean hasAmbiguousCallers(String symbolId) {
                return snapshots.hasAmbiguousCallers(snapshotId, symbolId);
            }

            @Override
            public List<String> symbolIdsInFile(String repo, String filePath) {
                return snapshots.symbolIdsInFile(snapshotId, filePath);
            }

            @Override
            public List<String> incomingCertainties(String symbolId) {
                return snapshots.incomingCertainties(snapshotId, symbolId);
            }

            @Override
            public Incoming incoming(List<String> symbolIds) {
                return snapshots.incoming(snapshotId, symbolIds);
            }

            @Override
            public List<String> supertypesOf(String typeId) {
                return snapshots.supertypesOf(snapshotId, typeId);
            }

            @Override
            public List<String> subtypesOf(String typeId) {
                return snapshots.subtypesOf(snapshotId, typeId);
            }
        };
    }
}
