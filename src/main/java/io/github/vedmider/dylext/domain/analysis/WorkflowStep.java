package io.github.vedmider.dylext.domain.analysis;

import java.util.Objects;
import java.util.concurrent.Callable;

/** One named sub-query of a workflow; {@code onFailure} is the limitation recorded if it fails (null = fatal). */
public record WorkflowStep(String name, Limitation onFailure, Callable<Object> task) {

    public WorkflowStep {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(task, "task");
    }
}
