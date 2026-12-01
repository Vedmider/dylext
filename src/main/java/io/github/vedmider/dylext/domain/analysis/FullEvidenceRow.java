package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** Lean full-verbosity evidence row (F-039): what and where, plus only what differs from the envelope. */
@JsonPropertyOrder({"id", "cat", "uri", "lines", "content", "revision", "provider",
        "freshness"})
public record FullEvidenceRow(@JsonIgnore Evidence evidence,
                              @JsonInclude(Include.NON_NULL) String revision,
                              @JsonInclude(Include.NON_NULL) String provider,
                              @JsonInclude(Include.NON_NULL) Freshness freshness) {

    /** The served row; the persisted {@link Evidence} stays reachable via {@link #unwrap}. */
    public static FullEvidenceRow of(Evidence e, String envelopeRevision) {
        return new FullEvidenceRow(e, e.revision() != null && e.revision().equals(envelopeRevision) ? null : e.revision(),
                "dylext_ast".equals(e.sourceProvider()) ? null : e.sourceProvider(),
                e.freshness() == Freshness.VERIFIED ? null : e.freshness());
    }

    @JsonProperty("id")
    public String id() {
        return evidence.evidenceId();
    }

    @JsonProperty("cat")
    public String cat() {
        return evidence.category().wire();
    }

    @JsonProperty("uri")
    public String uri() {
        return evidence.subjectUri();
    }

    @JsonProperty("lines")
    public String lines() {
        return evidence.startLine() + "-" + evidence.endLine();
    }

    @JsonProperty("content")
    public String content() {
        return evidence.content();
    }

    public static Evidence unwrap(Object row) {
        return row instanceof FullEvidenceRow f ? f.evidence() : (Evidence) row;
    }
}
