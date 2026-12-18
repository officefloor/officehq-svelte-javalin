package net.officefloor.hq.app;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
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

    private Database() {
    }

    public static DataSource dataSource() {
        return DATA_SOURCE;
    }

    /** Work done on one connection inside a transaction. */
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    /**
     * Run {@code work} in a transaction. The work commits it itself (see
     * {@link Audit#recordAndCommit}); whatever it has not committed when it returns or throws —
     * such as a refused change — is rolled back, so it changes nothing.
     */
    public static <T> T transaction(Work<T> work) throws SQLException {
        try (Connection c = DATA_SOURCE.getConnection()) {
            c.setAutoCommit(false);
            try {
                return work.run(c);
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * A connection to read the sheet with, for the signed-in user's screen: the sheet as it stands, or,
     * when the screen shows it as of a date ({@link AsOfView}), as it stood then — rewound in a
     * transaction that closing the connection rolls back, so the read changes nothing; or, when the
     * screen previews a date ({@link PreviewView}), its current records with that date as its today.
     */
    public static Connection read(io.javalin.http.Context ctx, String sheet) throws SQLException {
        java.time.LocalDate asof = AsOfView.date(ctx);
        java.time.LocalDate preview = asof == null ? PreviewView.date(ctx) : null;
        Connection c = DATA_SOURCE.getConnection();
        if (asof == null && preview == null) {
            return c;
        }
        try {
            c.setAutoCommit(false);
            if (asof != null) {
                AsOfView.rewind(c, sheet, asof);
                // The rates the sheet inherits are its ancestors' as they stood then too.
                for (String ancestor : Rates.chain(c, sheet)) {
                    AsOfView.rewind(c, ancestor, asof);
                }
            } else {
                PreviewView.apply(c, sheet, preview);
            }
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            c.setAutoCommit(true);
            c.close();
            throw e;
        }
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close")) {
                        try {
                            c.rollback();
                            c.setAutoCommit(true);
                        } finally {
                            c.close();
                        }
                        return null;
                    }
                    try {
                        return method.invoke(c, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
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
