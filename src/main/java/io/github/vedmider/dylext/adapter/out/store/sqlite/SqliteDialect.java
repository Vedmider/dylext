package io.github.vedmider.dylext.adapter.out.store.sqlite;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Rewrites the Postgres SQL of the stores into SQLite SQL (specs/S3.2); purely textual and stateless. */
public final class SqliteDialect {

    private static final Pattern ANY_PARAM = Pattern.compile("=\\s*ANY\\s*\\(\\s*\\?\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ALL_PARAM = Pattern.compile("<>\\s*ALL\\s*\\(\\s*\\?\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CAST = Pattern.compile("::(jsonb|json|text|int|integer|bigint|boolean)\\b");
    private static final Pattern ILIKE = Pattern.compile("\\bILIKE\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRING_AGG = Pattern.compile("\\bstring_agg\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEFT = Pattern.compile("\\bleft\\(\\s*([\\w.]+)\\s*,", Pattern.CASE_INSENSITIVE);
    private static final Pattern ESCAPED_CHAR = Pattern.compile("E'\\\\x([0-9a-fA-F]{2})'");
    private static final Pattern JSONB_FN = Pattern.compile("\\bjsonb_(\\w+)\\(");
    private static final Pattern SUBSTRING_FROM = Pattern.compile("\\bsubstring\\(\\s*([\\w.]+)\\s+FROM\\s+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REGEX_OP = Pattern.compile("\\s~\\s");
    private static final Pattern COLLATE_C = Pattern.compile("COLLATE\\s+\"C\"");
    private static final Pattern BOOL_OR = Pattern.compile("\\bbool_or\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANALYZE_MANY = Pattern.compile("^\\s*ANALYZE\\s+(\\w+(?:\\s*,\\s*\\w+)+)\\s*;?\\s*$",
            Pattern.CASE_INSENSITIVE);

    private SqliteDialect() {}

    public static String translate(String sql) {
        String s = ANY_PARAM.matcher(sql).replaceAll("IN (SELECT value FROM json_each(?))");
        s = ALL_PARAM.matcher(s).replaceAll("NOT IN (SELECT value FROM json_each(?))");
        s = CAST.matcher(s).replaceAll("");
        s = ILIKE.matcher(s).replaceAll("LIKE");
        s = LEFT.matcher(s).replaceAll("substr($1, 1,");
        s = ESCAPED_CHAR.matcher(s).replaceAll(m -> "char(" + Integer.parseInt(m.group(1), 16) + ")");
        s = JSONB_FN.matcher(s).replaceAll("json_$1(");
        s = SUBSTRING_FROM.matcher(s).replaceAll("substr($1, ");
        s = REGEX_OP.matcher(s).replaceAll(" REGEXP ");
        s = COLLATE_C.matcher(s).replaceAll("COLLATE BINARY");
        s = BOOL_OR.matcher(s).replaceAll("max(");
        return STRING_AGG.matcher(s).replaceAll("group_concat(");
    }

    /** One SQLite statement per Postgres statement, except a multi-table ANALYZE which SQLite cannot take. */
    public static List<String> statements(String sql) {
        Matcher m = ANALYZE_MANY.matcher(sql);
        if (m.matches()) {
            return Arrays.stream(m.group(1).split(",")).map(t -> "ANALYZE " + t.trim()).toList();
        }
        return List.of(translate(sql));
    }

    /** {@code String[]} arguments (Postgres arrays) become JSON array text for {@code json_each}. */
    public static Object[] args(Object[] args) {
        if (args == null) {
            return null;
        }
        Object[] out = args.clone();
        for (int i = 0; i < out.length; i++) {
            if (out[i] instanceof String[] a) {
                StringBuilder sb = new StringBuilder("[");
                for (int j = 0; j < a.length; j++) {
                    sb.append(j == 0 ? "" : ",").append('"')
                            .append(a[j].replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
                }
                out[i] = sb.append(']').toString();
            }
        }
        return out;
    }
}
