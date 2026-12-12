package net.officefloor.hq.app;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * The app's database: an in-memory H2 (it dies with the JVM, so every start is clean), pooled by
 * HikariCP. Obtain a connection with {@code Database.dataSource().getConnection()} in
 * try-with-resources.
 */
public final class Database {

    private static final HikariDataSource DATA_SOURCE = create();

    /**
     * The connection of an as-of view being served on this thread (see {@link AsOfController}): while
     * set, every connection handed out is this one, which never commits or closes, so what the
     * request reads is the sheet as restored on it.
     */
    private static final ThreadLocal<Connection> VIEW = new ThreadLocal<>();

    private static final DataSource SOURCE = new Source();

    private Database() {
    }

    public static DataSource dataSource() {
        return SOURCE;
    }

    /** Serves this thread's requests from {@code c} until {@link #endView}. */
    static void beginView(Connection c) {
        VIEW.set(c);
    }

    /** The view this thread served from, if any, no longer in use; the caller rolls it back. */
    static Connection endView() {
        Connection c = VIEW.get();
        VIEW.remove();
        return c;
    }

    /** A fresh pooled connection, never the view's. */
    static Connection pooled() throws SQLException {
        return DATA_SOURCE.getConnection();
    }

    private static Connection connection() throws SQLException {
        Connection view = VIEW.get();
        if (view == null) {
            return DATA_SOURCE.getConnection();
        }
        // Nothing done on a view is kept: commit, close and autocommit leave it as it is.
        return (Connection) Proxy.newProxyInstance(Database.class.getClassLoader(), new Class<?>[] { Connection.class },
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "close", "commit", "setAutoCommit", "rollback", "releaseSavepoint":
                            if (!"rollback".equals(method.getName()) || args == null || args.length == 0) {
                                return null;
                            }
                            break;
                        case "isClosed":
                            return false;
                        case "getAutoCommit":
                            return false;
                        default:
                            break;
                    }
                    try {
                        return method.invoke(view, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** The app's data source: the pool, or this thread's as-of view while one is served. */
    private static final class Source implements DataSource {
        @Override
        public Connection getConnection() throws SQLException {
            return connection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return connection();
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return DATA_SOURCE.getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            DATA_SOURCE.setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            DATA_SOURCE.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return DATA_SOURCE.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return DATA_SOURCE.getParentLogger();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            return DATA_SOURCE.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return DATA_SOURCE.isWrapperFor(iface);
        }
    }

    /** Work done on one connection inside a transaction. */
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    /**
     * Runs {@code work} in one transaction: it commits only if {@code work} returns normally, and
     * rolls back on any exception (a refusal, a failed audit write), so nothing is half-saved.
     */
    public static <T> T transaction(Work<T> work) throws SQLException {
        try (Connection c = connection()) {
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static HikariDataSource create() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:officehq;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        // Pooled connections are never retired: when HikariCP closes one at its default 30 min
        // max-lifetime, this in-memory H2 closes under the remaining sessions and every later
        // statement fails with "The database has been closed" while the health probe stays UP.
        // 0 means no lifetime.
        config.setMaxLifetime(0);
        return new HikariDataSource(config);
    }
}
