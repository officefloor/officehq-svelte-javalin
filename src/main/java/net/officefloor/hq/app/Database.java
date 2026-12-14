package net.officefloor.hq.app;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import javax.sql.DataSource;

/**
 * The app's database: an in-memory H2 (it dies with the JVM, so every start is clean), pooled by
 * HikariCP. Obtain a connection with {@code Database.dataSource().getConnection()} in
 * try-with-resources.
 */
public final class Database {

    private static final HikariDataSource DATA_SOURCE = create();

    /** The pool, its connections seeing the as-of view of the request being handled (AsOfView). */
    private static final DataSource VIEWED = viewed();

    private Database() {
    }

    /**
     * The connection pool. While a request is answered as of a date ({@link AsOfView}), a connection
     * taken on its thread sees the sheet as it stood then.
     */
    public static DataSource dataSource() {
        return VIEWED;
    }

    /** The pool, its connections always seeing the sheet as it stands. */
    static DataSource live() {
        return DATA_SOURCE;
    }

    private static DataSource viewed() {
        return (DataSource) Proxy.newProxyInstance(Database.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    Object result = invoke(method, DATA_SOURCE, args);
                    String schema = AsOfView.schema();
                    if (!(result instanceof Connection c) || schema == null) {
                        return result;
                    }
                    try (Statement st = c.createStatement()) {
                        st.execute("SET SCHEMA " + schema);
                    }
                    return Proxy.newProxyInstance(Database.class.getClassLoader(), new Class<?>[] {Connection.class},
                            (p, m, a) -> {
                                if (m.getName().equals("close") && !c.isClosed()) {
                                    try (Statement st = c.createStatement()) {
                                        st.execute("SET SCHEMA PUBLIC");
                                    }
                                }
                                return invoke(m, c, a);
                            });
                });
    }

    private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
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
