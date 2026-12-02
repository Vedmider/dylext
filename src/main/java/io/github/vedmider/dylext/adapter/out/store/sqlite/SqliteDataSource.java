package io.github.vedmider.dylext.adapter.out.store.sqlite;

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.MessageDigest;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.sqlite.Function;
import org.sqlite.SQLiteConnection;

/**
 * Wraps the pooled SQLite DataSource so the Postgres-flavoured store SQL runs unchanged (specs/S3.2): statements are
 * translated by {@link SqliteDialect}, String[] / Array parameters become JSON text, JSON text columns read back as
 * {@link Array}, and the functions SQLite lacks are registered on each physical connection.
 */
public final class SqliteDataSource implements DataSource {

    private final DataSource delegate;
    private final Set<SQLiteConnection> prepared = Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));

    public SqliteDataSource(DataSource delegate) {
        this.delegate = delegate;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(delegate.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(delegate.getConnection(username, password));
    }

    private Connection wrap(Connection c) throws SQLException {
        SQLiteConnection raw = c.unwrap(SQLiteConnection.class);
        if (prepared.add(raw)) {
            registerFunctions(raw);
        }
        Connection[] self = new Connection[1];
        self[0] = proxy(Connection.class, c, (m, args) -> switch (m.getName()) {
            case "prepareStatement" -> {
                Object[] a = args.clone();
                a[0] = SqliteDialect.translate((String) a[0]);
                yield preparedStatement((PreparedStatement) m.invoke(c, a), self[0]);
            }
            case "createStatement" -> statement((Statement) m.invoke(c, args));
            case "createArrayOf" -> new JsonArray((Object[]) args[1]);
            default -> m.invoke(c, args);
        });
        return self[0];
    }

    private static PreparedStatement preparedStatement(PreparedStatement ps, Connection owner) {
        return proxy(PreparedStatement.class, ps, (m, args) -> switch (m.getName()) {
            case "getConnection" -> owner;   // so createArrayOf on ps.getConnection() is ours too
            case "setObject" -> {
                if (args[1] instanceof String[] || args[1] instanceof Object[]) {
                    ps.setString((Integer) args[0], (String) SqliteDialect.args(new Object[]{toStrings(args[1])})[0]);
                    yield null;
                }
                yield m.invoke(ps, args);
            }
            case "setArray" -> {
                if (args[1] == null) {
                    ps.setNull((Integer) args[0], java.sql.Types.VARCHAR);
                    yield null;
                }
                ps.setString((Integer) args[0], (String) SqliteDialect.args(new Object[]{toStrings(((Array) args[1]).getArray())})[0]);
                yield null;
            }
            case "executeQuery" -> resultSet((ResultSet) m.invoke(ps, args));
            case "getResultSet" -> resultSet((ResultSet) m.invoke(ps, args));
            default -> m.invoke(ps, args);
        });
    }

    private static Statement statement(Statement st) {
        return proxy(Statement.class, st, (m, args) -> {
            if (args != null && args.length > 0 && args[0] instanceof String sql
                    && List.of("execute", "executeUpdate", "executeQuery", "addBatch").contains(m.getName())) {
                List<String> parts = SqliteDialect.statements(sql);
                Object result = null;
                for (String part : parts) {
                    Object[] a = args.clone();
                    a[0] = part;
                    result = m.invoke(st, a);
                }
                return m.getName().equals("executeQuery") ? resultSet((ResultSet) result) : result;
            }
            return m.getName().equals("getResultSet") ? resultSet((ResultSet) m.invoke(st, args)) : m.invoke(st, args);
        });
    }

    private static ResultSet resultSet(ResultSet rs) {
        if (rs == null) {
            return null;
        }
        return proxy(ResultSet.class, rs, (m, args) -> {
            if (m.getName().equals("getArray")) {
                String json = args[0] instanceof Integer i ? rs.getString(i) : rs.getString((String) args[0]);
                return json == null ? null : new JsonArray(parseJsonStrings(json));
            }
            return m.invoke(rs, args);
        });
    }

    private static String[] toStrings(Object array) {
        Object[] a = (Object[]) array;
        String[] out = new String[a.length];
        for (int i = 0; i < a.length; i++) {
            out[i] = a[i] == null ? null : a[i].toString();
        }
        return out;
    }

    static String[] parseJsonStrings(String json) {
        List<String> out = new java.util.ArrayList<>();
        StringBuilder cur = null;
        for (int i = 0; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (cur == null) {
                if (ch == '"') {
                    cur = new StringBuilder();
                }
            } else if (ch == '\\' && i + 1 < json.length()) {
                cur.append(json.charAt(++i));
            } else if (ch == '"') {
                out.add(cur.toString());
                cur = null;
            } else {
                cur.append(ch);
            }
        }
        return out.toArray(String[]::new);
    }

    private static void registerFunctions(SQLiteConnection c) throws SQLException {
        Function.create(c, "regexp_replace", new Function() {
            @Override
            protected void xFunc() throws SQLException {
                String s = value_text(0);
                result(s == null ? null : s.replaceFirst(value_text(1), java.util.regex.Matcher.quoteReplacement(value_text(2))));   // Postgres default: first match
            }
        });
        Function.create(c, "md5", new Function() {
            @Override
            protected void xFunc() throws SQLException {
                String s = value_text(0);
                try {
                    result(s == null ? null : HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                            .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new SQLException(e);
                }
            }
        });
        Function.create(c, "regexp", new Function() {
            @Override
            protected void xFunc() throws SQLException {
                String s = value_text(1);
                result(s != null && java.util.regex.Pattern.compile(value_text(0)).matcher(s).find() ? 1 : 0);
            }
        });
        Function now = new Function() {
            @Override
            protected void xFunc() throws SQLException {
                result(System.currentTimeMillis());
            }
        };
        Function.create(c, "now", now);
        Function.create(c, "clock_timestamp", now);
    }

    @FunctionalInterface
    private interface Handler {
        Object handle(Method m, Object[] args) throws Throwable;
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, T target, Handler h) {
        InvocationHandler ih = (p, m, args) -> {
            try {
                return h.handle(m, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (T) Proxy.newProxyInstance(SqliteDataSource.class.getClassLoader(), new Class<?>[]{type}, ih);
    }

    /** A Postgres-style text[] backed by a String[] (read from / written as JSON text). */
    static final class JsonArray implements Array {
        private final Object[] values;

        JsonArray(Object[] values) {
            this.values = values;
        }

        @Override
        public String getBaseTypeName() {
            return "text";
        }

        @Override
        public int getBaseType() {
            return java.sql.Types.VARCHAR;
        }

        @Override
        public Object getArray() {
            return toStrings(values);
        }

        @Override
        public Object getArray(Map<String, Class<?>> map) {
            return getArray();
        }

        @Override
        public Object getArray(long index, int count) {
            return java.util.Arrays.copyOfRange(toStrings(values), (int) index - 1, (int) index - 1 + count);
        }

        @Override
        public Object getArray(long index, int count, Map<String, Class<?>> map) {
            return getArray(index, count);
        }

        @Override
        public ResultSet getResultSet() throws SQLException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public ResultSet getResultSet(Map<String, Class<?>> map) throws SQLException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public ResultSet getResultSet(long index, int count) throws SQLException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public ResultSet getResultSet(long index, int count, Map<String, Class<?>> map) throws SQLException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public void free() {
        }
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return iface.isInstance(this) ? (T) this : delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }
}
