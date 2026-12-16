package net.officefloor.hq.app;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * The app's database: an in-memory H2 (it dies with the JVM, so every start is clean), pooled by
 * HikariCP. Obtain a connection with {@code Database.dataSource().getConnection()} in
 * try-with-resources.
 */
public final class Database {

    private static final HikariDataSource DATA_SOURCE = create();

    private Database() {
    }

    /** The schema this thread's connections read, while a request is answered as of a date. */
    private static final ThreadLocal<String> SCHEMA = new ThreadLocal<>();

    /** Work run with {@link #within}. */
    interface Work {
        void run() throws Exception;
    }

    /**
     * The connection pool; while {@link #within} runs on this thread, every connection it gives
     * out reads the schema named there instead of the app's own.
     */
    public static DataSource dataSource() {
        String schema = SCHEMA.get();
        return schema == null ? DATA_SOURCE : new Within(schema);
    }

    /** The pool itself: connections reading the app's own schema, as of a date or not. */
    static DataSource primary() {
        return DATA_SOURCE;
    }

    /** Runs {@code work} with every connection this thread obtains reading {@code schema} (AsOf). */
    static void within(String schema, Work work) throws Exception {
        String was = SCHEMA.get();
        SCHEMA.set(schema);
        try {
            work.run();
        } finally {
            if (was == null) {
                SCHEMA.remove();
            } else {
                SCHEMA.set(was);
            }
        }
    }

    /** The pool's connections, each set to read a schema and set back to PUBLIC when closed. */
    private record Within(String schema) implements DataSource {

        @Override
        public Connection getConnection() throws SQLException {
            Connection raw = DATA_SOURCE.getConnection();
            try (Statement st = raw.createStatement()) {
                st.execute("SET SCHEMA " + schema);
            } catch (SQLException | RuntimeException e) {
                raw.close();
                throw e;
            }
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("close") && method.getParameterCount() == 0) {
                            try (Statement st = raw.createStatement()) {
                                st.execute("SET SCHEMA PUBLIC");
                            } finally {
                                raw.close();
                            }
                            return null;
                        }
                        try {
                            return method.invoke(raw, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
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
