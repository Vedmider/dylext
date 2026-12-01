package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.github.vedmider.dylext.domain.port.out.VcsClient.WorkingChange;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** Content identity of the uncommitted changes under a root (specs/S2.2); null when the tree is clean. */
public class WorktreeFingerprint {

    /** The working tree as one read: its fingerprint (null when clean) and the changes it was computed from. */
    public record State(String fingerprint, List<WorkingChange> changes) {
        static final State UNKNOWN = new State(null, List.of());
    }

    private final VcsClient vcs;

    public WorktreeFingerprint(VcsClient vcs) {
        this.vcs = vcs;
    }

    public String of(String root) {
        return state(root).fingerprint();
    }

    /** Never throws: a failing status read is reported as a clean, unknown state. */
    public State state(String root) {
        try {
            List<WorkingChange> changes = vcs.workingChanges(root, null).stream()
                    .sorted(Comparator.comparing(WorkingChange::path)).toList();
            if (changes.isEmpty()) {
                return new State(null, List.of());
            }
            MessageDigest all = MessageDigest.getInstance("SHA-256");
            for (WorkingChange c : changes) {
                String line = c.path() + "\0" + c.changeType() + "\0" + contentHash(root, c) + "\n";
                all.update(line.getBytes(StandardCharsets.UTF_8));
            }
            return new State(HexFormat.of().formatHex(all.digest()), changes);
        } catch (Exception e) {
            return State.UNKNOWN;
        }
    }

    private static String contentHash(String root, WorkingChange c) throws Exception {
        if ("DELETE".equals(c.changeType())) {
            return "-";
        }
        byte[] bytes = Files.readAllBytes(Path.of(root).resolve(c.path()));
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
