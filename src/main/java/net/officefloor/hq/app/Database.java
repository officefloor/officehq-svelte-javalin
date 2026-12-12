package net.officefloor.hq.app;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;

/**
 * The app's database: an in-memory H2 (it dies with the JVM, so every start is clean), pooled by
 * HikariCP. Obtain a connection with {@code Database.dataSource().getConnection()} in
 * try-with-resources.
 */
public final class Database {

    private static final HikariDataSource DATA_SOURCE = create("officehq");

    /**
     * A second in-memory H2 with the same schema, holding one sheet as it stood at the end of a past
     * date for an as-of view (see {@link AsOf}). It is never the store: nothing is changed in it but
     * by {@link AsOf} rebuilding it.
     */
    private static final HikariDataSource AS_OF_SOURCE = create("officehq_asof");

    /** The data source a request reads from instead of the store, while it is served as of a date. */
    private static final ThreadLocal<DataSource> OVERRIDE = new ThreadLocal<>();

    private Database() {
    }

    /** The store; or, while a request is served as of a date, the as-of copy it reads. */
    public static DataSource dataSource() {
        DataSource override = OVERRIDE.get();
        return override == null ? DATA_SOURCE : override;
    }

    /** The store itself, whatever the request is served from. */
    static DataSource store() {
        return DATA_SOURCE;
    }

    /** The as-of copy (see {@link AsOf}). */
    static DataSource asOfCopy() {
        return AS_OF_SOURCE;
    }

    /** Serves the rest of this request from the as-of copy (true) or the store (false). */
    static void readAsOf(boolean asOf) {
        if (asOf) {
            OVERRIDE.set(AS_OF_SOURCE);
        } else {
            OVERRIDE.remove();
        }
    }

    private static HikariDataSource create(String name) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1");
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
