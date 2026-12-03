package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.domain.model.EmbedText;
import io.github.vedmider.dylext.domain.port.out.EmbeddingStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Symbol vectors (specs/S5.11b): pgvector on Postgres, int8-quantized BLOBs on SQLite. */
@Repository
public class PgEmbeddingStore implements EmbeddingStore {

    private static final String NOT_MODULE = "s.kind <> 'MODULE' AND s.symbol_path <> '<module>'";

    private final JdbcTemplate jdbc;
    private final boolean sqlite;

    public PgEmbeddingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.sqlite = StoreDialect.isSqlite(jdbc);
    }

    @Override
    public int backfillKeys(int limit) {
        List<Object[]> updates = jdbc.query("SELECT s.id, s.kind, s.name, s.signature, s.doc_first_line, s.file_path "
                        + "FROM symbols s WHERE s.embed_key IS NULL AND " + NOT_MODULE + " LIMIT ?",
                (rs, i) -> new Object[]{EmbedText.key(EmbedText.of(rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6))), rs.getString(1)}, limit);
        if (!updates.isEmpty()) {
            jdbc.batchUpdate("UPDATE symbols SET embed_key = ? WHERE id = ?", updates);
        }
        return updates.size();
    }

    @Override
    public List<Pending> missing(String model, int limit) {
        Map<String, Pending> out = new LinkedHashMap<>();
        jdbc.query("""
                SELECT s.embed_key, s.kind, s.name, s.signature, s.doc_first_line, s.file_path,
                       CASE WHEN s.kind IN ('CLASS','INTERFACE','ENUM','RECORD') THEN 0
                            WHEN s.language = 'java' AND s.kind IN ('METHOD','CONSTRUCTOR')
                                 AND (s.signature LIKE 'public %' OR s.signature LIKE '% public %') THEN 1
                            WHEN s.language <> 'java' AND s.kind IN ('METHOD','CONSTRUCTOR')
                                 AND s.name NOT LIKE '\\_%' ESCAPE '\\' THEN 1
                            ELSE 2 END AS pri
                FROM symbols s
                WHERE s.embed_key IS NOT NULL AND""" + " " + NOT_MODULE + """
                  AND NOT EXISTS (SELECT 1 FROM symbol_embeddings e WHERE e.embed_key = s.embed_key AND e.model = ?)
                ORDER BY pri, s.embed_key
                LIMIT ?
                """, rs -> {
            if (out.size() < limit) {
                out.putIfAbsent(rs.getString(1), new Pending(rs.getString(1), EmbedText.of(rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6))));
            }
        }, model, limit * 4);
        return new ArrayList<>(out.values());
    }

    @Override
    public void save(String model, int dims, List<String> keys, List<float[]> vectors) {
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            float[] v = vectors.get(i);
            if (sqlite) {
                float max = 0;
                for (float f : v) {
                    max = Math.max(max, Math.abs(f));
                }
                float scale = max == 0 ? 1f : max / 127f;
                ByteBuffer b = ByteBuffer.allocate(v.length);
                for (float f : v) {
                    b.put((byte) Math.round(f / scale));
                }
                rows.add(new Object[]{keys.get(i), model, dims, b.array(), scale});
            } else {
                rows.add(new Object[]{keys.get(i), model, dims, literal(v)});
            }
        }
        jdbc.batchUpdate(sqlite
                ? "INSERT INTO symbol_embeddings (embed_key, model, dims, vec, scale) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING"
                : "INSERT INTO symbol_embeddings (embed_key, model, dims, vec) VALUES (?,?,?,CAST(? AS vector)) "
                        + "ON CONFLICT DO NOTHING", rows);
    }

    private static String literal(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            sb.append(i == 0 ? "" : ",").append(v[i]);
        }
        return sb.append(']').toString();
    }

    @Override
    public Progress progress(String repo, String model) {
        return jdbc.queryForObject("SELECT count(*), sum(CASE WHEN EXISTS (SELECT 1 FROM symbol_embeddings e "
                        + "WHERE e.embed_key = s.embed_key AND e.model = ?) THEN 1 ELSE 0 END) FROM symbols s "
                        + "WHERE s.repo = ? AND " + NOT_MODULE,
                (rs, i) -> new Progress(rs.getInt(2), rs.getInt(1)), model, repo);
    }

    @Override
    public int collectGarbage(String model) {
        return jdbc.update("DELETE FROM symbol_embeddings WHERE model <> ? OR NOT EXISTS "
                + "(SELECT 1 FROM symbols s WHERE s.embed_key = symbol_embeddings.embed_key)", model);
    }
}
