package io.github.vedmider.dylext.domain.analysis;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** Lean full-verbosity evidence row (F-039): what and where, plus only what differs from the envelope. */
@JsonPropertyOrder({"id", "cat", "uri", "lines", "content", "revision", "provider",
        "freshness"})
@com.fasterxml.jackson.databind.annotation.JsonSerialize(using = FullEvidenceRow.Positional.class)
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

    /** Header of the positional row (S1.11c); the 6th element is present only when the row deviates. */
    public static final List<String> COLUMNS = List.of("id", "cat", "uri", "lines", "content", "deviations");

    /** The {@code columns} value for a payload: the header when its rows are full rows, else null (compact). */
    public static List<String> columnsFor(List<?> evidence) {
        return !evidence.isEmpty() && evidence.get(0) instanceof FullEvidenceRow ? COLUMNS : null;
    }

    static final class Positional extends com.fasterxml.jackson.databind.JsonSerializer<FullEvidenceRow> {
        @Override
        public void serialize(FullEvidenceRow r, com.fasterxml.jackson.core.JsonGenerator g,
                              com.fasterxml.jackson.databind.SerializerProvider p) throws java.io.IOException {
            g.writeStartArray();
            g.writeString(r.id());
            g.writeString(r.cat());
            g.writeString(r.uri());
            g.writeString(r.lines());
            g.writeString(r.content());
            ImpactCertainty c = r.evidence().certainty();
            String cert = c == null || c == ImpactCertainty.CONFIRMED ? null : c.wire();
            int distance = r.evidence().distance();
            if (r.revision() != null || r.provider() != null || r.freshness() != null || cert != null
                    || distance > 1) {
                g.writeStartObject();
                if (r.revision() != null) {
                    g.writeStringField("revision", r.revision());
                }
                if (r.provider() != null) {
                    g.writeStringField("provider", r.provider());
                }
                if (r.freshness() != null) {
                    g.writeObjectField("freshness", r.freshness());
                }
                if (cert != null) {
                    g.writeStringField("certainty", cert);
                }
                if (distance > 1) {
                    g.writeNumberField("distance", distance);
                }
                g.writeEndObject();
            }
            g.writeEndArray();
        }
    }
}
