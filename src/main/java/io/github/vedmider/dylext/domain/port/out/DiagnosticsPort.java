package io.github.vedmider.dylext.domain.port.out;

import java.time.Duration;
import java.util.List;

/** Extended-path analyzer producing SARIF (S4.4); results are cached per {@code key} so a slow run is never repeated. */
public interface DiagnosticsPort {

    enum Status { DONE, RUNNING, FAILED, NONE }

    record Run(Status status, String sarif, String reason) {
    }

    /** Waits at most {@code deadline}; RUNNING leaves the analyzer running and caches its output under {@code key}. */
    Run run(String root, List<String> files, String key, Duration deadline);

    /** The configured deadline for one wait. */
    Duration deadline();
}
