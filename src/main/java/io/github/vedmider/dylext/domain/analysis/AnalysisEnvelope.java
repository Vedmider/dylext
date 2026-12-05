package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The revision-stamped envelope wrapping every Dylext analysis result (§16.A). Immutable; {@code omitted}
 * and {@code limitations} are never null and are unmodifiable. Build via {@link #builder()}.
 */
public record AnalysisEnvelope(String analysisId, String repoId, String repoRevision,
                               AnalysisStatus status, Object payload, int tokensUsed,
                               @JsonInclude(JsonInclude.Include.NON_DEFAULT) int tokenBudget,
                               @JsonInclude(JsonInclude.Include.NON_EMPTY) List<OmittedEntry> omitted,
                               @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Limitation> limitations,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String snapshotId,
                               @JsonInclude(JsonInclude.Include.NON_EMPTY)
                               java.util.Map<String, Object> limitationDetails,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Sufficiency sufficiency,
                               @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean dirty) {

    public AnalysisEnvelope {
        Objects.requireNonNull(analysisId, "analysisId");
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(repoRevision, "repoRevision");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(payload, "payload");
        omitted = omitted == null ? List.of() : List.copyOf(omitted);
        limitations = dedup(limitations);
        limitationDetails = limitationDetails == null ? java.util.Map.of() : java.util.Map.copyOf(limitationDetails);
    }

    public AnalysisEnvelope(String analysisId, String repoId, String repoRevision, AnalysisStatus status,
                            Object payload, int tokensUsed, int tokenBudget, List<OmittedEntry> omitted,
                            List<Limitation> limitations, String snapshotId) {
        this(analysisId, repoId, repoRevision, status, payload, tokensUsed, tokenBudget, omitted, limitations,
                snapshotId, java.util.Map.of(), null, false);
    }

    private static List<Limitation> dedup(List<Limitation> in) {
        if (in == null) {
            return List.of();
        }
        List<Limitation> out = new ArrayList<>(in.size());
        for (Limitation l : in) {
            if (!out.contains(l)) {
                out.add(l);
            }
        }
        return List.copyOf(out);
    }

    /** Pre-S2.6 shape: no snapshot recorded. */
    public AnalysisEnvelope(String analysisId, String repoId, String repoRevision, AnalysisStatus status,
                            Object payload, int tokensUsed, int tokenBudget, List<OmittedEntry> omitted,
                            List<Limitation> limitations) {
        this(analysisId, repoId, repoRevision, status, payload, tokensUsed, tokenBudget, omitted, limitations, null);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String analysisId;
        private String repoId;
        private String repoRevision;
        private AnalysisStatus status;
        private Object payload;
        private int tokensUsed;
        private int tokenBudget;
        private List<OmittedEntry> omitted;
        private List<Limitation> limitations;
        private String snapshotId;
        private java.util.Map<String, Object> limitationDetails;
        private Sufficiency sufficiency;
        private boolean dirty;

        public Builder analysisId(String v) { this.analysisId = v; return this; }
        public Builder repoId(String v) { this.repoId = v; return this; }
        public Builder repoRevision(String v) { this.repoRevision = v; return this; }
        public Builder status(AnalysisStatus v) { this.status = v; return this; }
        public Builder payload(Object v) { this.payload = v; return this; }
        public Builder tokensUsed(int v) { this.tokensUsed = v; return this; }
        public Builder tokenBudget(int v) { this.tokenBudget = v; return this; }
        public Builder omitted(List<OmittedEntry> v) { this.omitted = v; return this; }
        public Builder limitations(List<Limitation> v) { this.limitations = v; return this; }
        public Builder snapshotId(String v) { this.snapshotId = v; return this; }
        public Builder limitationDetails(java.util.Map<String, Object> v) { this.limitationDetails = v; return this; }
        public Builder sufficiency(Sufficiency v) { this.sufficiency = v; return this; }
        public Builder dirty(boolean v) { this.dirty = v; return this; }

        public AnalysisEnvelope build() {
            String id = analysisId != null ? analysisId : UuidV7.generate().toString();
            return new AnalysisEnvelope(id, repoId, repoRevision, status, payload,
                    tokensUsed, tokenBudget, omitted, limitations, snapshotId, limitationDetails, sufficiency, dirty);
        }
    }
}
