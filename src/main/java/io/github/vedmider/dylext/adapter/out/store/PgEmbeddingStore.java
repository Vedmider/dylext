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
    private final org.springframework.transaction.support.TransactionTemplate tx;

    public PgEmbeddingStore(JdbcTemplate jdbc, org.springframework.transaction.PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.sqlite = StoreDialect.isSqlite(jdbc);
        this.tx = new org.springframework.transaction.support.TransactionTemplate(txm);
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
    public List<Pending> missing(String model, int limit, List<String> preferredRepos) {
        Map<String, Pending> out = new LinkedHashMap<>();
        List<String> prefer = preferredRepos == null ? List.of() : preferredRepos.stream().limit(20).toList();
        String preferred = prefer.isEmpty() ? "1"
                : "CASE WHEN s.repo IN (" + String.join(",", java.util.Collections.nCopies(prefer.size(), "?"))
                + ") THEN 0 ELSE 1 END";
        List<Object> args = new ArrayList<>(prefer);
        args.add(model);
        args.add(limit * 4);
        jdbc.query("SELECT s.embed_key, s.kind, s.name, s.signature, s.doc_first_line, s.file_path, " + preferred
                + " AS wanted, " + """
                       CASE WHEN s.kind IN ('CLASS','INTERFACE','ENUM','RECORD') THEN 0
                            WHEN s.language = 'java' AND s.kind IN ('METHOD','CONSTRUCTOR')
                                 AND (s.signature LIKE 'public %' OR s.signature LIKE '% public %') THEN 1
                            WHEN s.language <> 'java' AND s.kind IN ('METHOD','CONSTRUCTOR')
                                 AND s.name NOT LIKE '\\_%' ESCAPE '\\' THEN 1
                            ELSE 2 END AS pri
                FROM symbols s
                WHERE s.embed_key IS NOT NULL AND""" + " " + NOT_MODULE + """
                  AND NOT EXISTS (SELECT 1 FROM symbol_embeddings e WHERE e.embed_key = s.embed_key AND e.model = ?)
                ORDER BY wanted, pri, s.embed_key
                LIMIT ?
                """, rs -> {
            if (out.size() < limit) {
                out.putIfAbsent(rs.getString(1), new Pending(rs.getString(1), EmbedText.of(rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6))));
            }
        }, args.toArray());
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
    public List<Scored> nearest(String repo, String model, float[] query, int limit, String pathPrefix) {
        String prefix = pathPrefix == null || pathPrefix.isBlank() ? null : pathPrefix.replace("%", "\\%")
                .replace("_", "\\_") + "%";
        String where = "s.repo = ? AND " + NOT_MODULE + (prefix == null ? "" : " AND s.file_path LIKE ? ESCAPE '\\'");
        if (!sqlite) {
            String q = literal(query);
            List<Object> args = new ArrayList<>(List.of(q, model, repo));
            if (prefix != null) {
                args.add(prefix);
            }
            args.add(q);
            args.add(limit);
            // The JDBC driver switches to a generic plan after 5 runs: 761 ms vs 126 ms custom on 20k symbols.
            return tx.execute(st -> {
                jdbc.execute("SET LOCAL plan_cache_mode = force_custom_plan");
                return jdbc.query("SELECT s.id, 1 - (e.vec <=> CAST(? AS vector)) AS sim FROM symbols s "
                                + "JOIN symbol_embeddings e ON e.embed_key = s.embed_key AND e.model = ? WHERE " + where
                                + " ORDER BY e.vec <=> CAST(? AS vector), s.id LIMIT ?",
                        (rs, i) -> new Scored(rs.getString(1), rs.getDouble(2)), args.toArray());
            });
        }
        List<Object> args = new ArrayList<>(List.of(model, repo));
        if (prefix != null) {
            args.add(prefix);
        }
        double qn = norm(query);
        List<Scored> all = jdbc.query("SELECT s.id, e.vec, e.scale FROM symbols s JOIN symbol_embeddings e "
                        + "ON e.embed_key = s.embed_key AND e.model = ? WHERE " + where,
                (rs, i) -> {
                    byte[] v = rs.getBytes(2);
                    float scale = rs.getFloat(3);
                    double dot = 0;
                    double vn = 0;
                    for (int k = 0; k < v.length && k < query.length; k++) {
                        double x = v[k] * scale;
                        dot += x * query[k];
                        vn += x * x;
                    }
                    return new Scored(rs.getString(1), vn == 0 || qn == 0 ? 0 : dot / (Math.sqrt(vn) * qn));
                }, args.toArray());
        return all.stream().sorted(java.util.Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(Scored::symbolId)).limit(limit).toList();
    }

    private static double norm(float[] v) {
        double s = 0;
        for (float f : v) {
            s += f * f;
        }
        return Math.sqrt(s);
    }

    @Override
    public int collectGarbage(String model) {
        return jdbc.update("DELETE FROM symbol_embeddings WHERE model <> ? OR NOT EXISTS "
                + "(SELECT 1 FROM symbols s WHERE s.embed_key = symbol_embeddings.embed_key)", model);
    }
}
