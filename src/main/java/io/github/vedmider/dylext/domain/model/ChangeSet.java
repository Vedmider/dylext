package io.github.vedmider.dylext.domain.model;

import io.github.vedmider.dylext.domain.port.out.VcsClient.Hunk;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** A change mapped to symbols once, so review, impact and rule checks see identical spans (S4.1). */
public record ChangeSet(
        String changesetId,
        String repo,
        String mode,
        String baseRevision,
        String headRevision,
        boolean isDirty,
        List<ChangedFile> changedFiles,
        List<String> affectedSymbolIds,
        String snapshotId) {

    public static final String COMMIT = "commit";
    public static final String WORKING_TREE = "working_tree";
    public static final String PR_CUMULATIVE = "pr_cumulative";

    public ChangeSet {
        changedFiles = List.copyOf(changedFiles);
        affectedSymbolIds = List.copyOf(affectedSymbolIds);
    }

    public ChangeSet(String changesetId, String repo, String mode, String baseRevision, String headRevision,
                     boolean isDirty, List<ChangedFile> changedFiles, List<String> affectedSymbolIds) {
        this(changesetId, repo, mode, baseRevision, headRevision, isDirty, changedFiles, affectedSymbolIds, null);
    }

    public ChangeSet withSnapshotId(String id) {
        return new ChangeSet(changesetId, repo, mode, baseRevision, headRevision, isDirty, changedFiles,
                affectedSymbolIds, id);
    }

    /** {@code unmapped} is null when the file was parsed, else binary | unsupported | parser_unreachable. */
    public record ChangedFile(String changeType, String oldPath, String newPath, List<Hunk> hunks,
                              List<SymbolChange> symbols, String unmapped) {
        public ChangedFile {
            hunks = List.copyOf(hunks);
            symbols = List.copyOf(symbols);
        }
    }

    /** {@code relationshipsBefore/After}: the symbol's {@code @kind:target} relationships (S5.28 part 3). */
    public record SymbolChange(String symbolChange, String kind, String name, String beforeId, String afterId,
                               Integer startLine, Integer endLine,
                               @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> relationshipsBefore,
                               @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> relationshipsAfter) {
        public SymbolChange {
            relationshipsBefore = relationshipsBefore == null ? List.of() : List.copyOf(relationshipsBefore);
            relationshipsAfter = relationshipsAfter == null ? List.of() : List.copyOf(relationshipsAfter);
        }

        public SymbolChange(String symbolChange, String kind, String name, String beforeId, String afterId,
                            Integer startLine, Integer endLine) {
            this(symbolChange, kind, name, beforeId, afterId, startLine, endLine, List.of(), List.of());
        }
    }
}
