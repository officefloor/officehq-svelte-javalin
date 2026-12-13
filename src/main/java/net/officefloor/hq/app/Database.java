package net.officefloor.hq.app;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * The app's database: an in-memory H2 (it dies with the JVM, so every start is clean), pooled by
 * HikariCP. Obtain a connection with {@code Database.dataSource().getConnection()} in
 * try-with-resources.
 */
public final class Database {

    private static final HikariDataSource DATA_SOURCE = create();

    /** The connection of the transaction running on this thread, if any. */
    private static final ThreadLocal<Connection> CURRENT = new ThreadLocal<>();

    private Database() {
    }

    /** The connection of the transaction running on this thread, or null outside one. */
    static Connection current() {
        return CURRENT.get();
    }

    /**
     * The app's data source. During a read served as of a date (see {@link AsOf}) its connections
     * read the scratch schema holding the sheet as it stood then, instead of the live tables.
     */
    public static DataSource dataSource() {
        String view = AsOf.view();
        return view == null ? DATA_SOURCE : viewOf(view);
    }

    private static DataSource viewOf(String schema) {
        return (DataSource) Proxy.newProxyInstance(Database.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    try {
                        Object out = method.invoke(DATA_SOURCE, args);
                        if (out instanceof Connection conn && method.getName().equals("getConnection")) {
                            conn.setSchema(schema);
                        }
                        return out;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** Work done on one connection inside a transaction. */
    @FunctionalInterface
    public interface Work {
        void run(Connection c) throws SQLException;
    }

    /**
     * Run a change in one transaction: it commits only when {@code work} returns normally, so a
     * change refused part-way (any exception, including a failed audit write) writes nothing.
     * Write the change's audit record as the last step of {@code work}.
     */
    public static void inTransaction(Work work) throws SQLException {
        try (Connection c = dataSource().getConnection()) {
            c.setAutoCommit(false);
            Connection outer = CURRENT.get();
            CURRENT.set(c);
            try {
                work.run(c);
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                if (outer == null) {
                    CURRENT.remove();
                } else {
                    CURRENT.set(outer);
                }
                c.setAutoCommit(true);
            }
        }
    }

    private static HikariDataSource create() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:officehq;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        // the schema a connection goes back to when it is returned (a read as of a date moves it)
        config.setSchema("PUBLIC");
        // Pooled connections are never retired: when HikariCP closes one at its default 30 min
        // max-lifetime, this in-memory H2 closes under the remaining sessions and every later
        // statement fails with "The database has been closed" while the health probe stays UP.
        // 0 means no lifetime.
        config.setMaxLifetime(0);
        return new HikariDataSource(config);
    }
}
