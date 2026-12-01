package io.github.vedmider.dylext.domain.analysis;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Inputs to one orchestrated workflow run. */
public record WorkflowRequest(String repoId, String repoRevision, String workflow, int tokenBudget,
                              Duration timeout, List<WorkflowStep> steps) {

    public WorkflowRequest {
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(repoRevision, "repoRevision");
        Objects.requireNonNull(workflow, "workflow");
        Objects.requireNonNull(timeout, "timeout");
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
    }
}
