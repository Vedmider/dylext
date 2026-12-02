package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Finding;
import java.util.List;

/** Post-edit review of a commit or the working tree (S4.2); {@code candidates} are caller-submitted findings. */
public interface ReviewChangeUseCase {

    AnalysisEnvelope review(String repo, String mode, String commit, List<Finding> candidates, int limit);
}
