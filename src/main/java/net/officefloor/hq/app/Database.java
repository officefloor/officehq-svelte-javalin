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
     * A second, scratch database with the same schema: it holds a sheet as it stood on an as-of date
     * while a read of that view is answered (see {@code AsOfView}). Its referential integrity is off, as
     * one sheet's rows are put into it on their own.
     */
    private static final HikariDataSource SCRATCH = create("officehq_asof");

    /** Whether the request this thread handles reads the scratch database (an as-of view). */
    private static final ThreadLocal<Boolean> USE_SCRATCH = ThreadLocal.withInitial(() -> false);

    private Database() {
    }

    /** The store; the scratch database instead while this thread answers a read of an as-of view. */
    public static DataSource dataSource() {
        return USE_SCRATCH.get() ? SCRATCH : DATA_SOURCE;
    }

    /** The scratch database for as-of views. */
    static DataSource scratch() {
        return SCRATCH;
    }

    /** The store itself, even while this thread answers a read of an as-of view. */
    static DataSource store() {
        return DATA_SOURCE;
    }

    /** Whether this thread's reads go to the scratch database (an as-of view). */
    static boolean usingScratch() {
        return USE_SCRATCH.get();
    }

    /** Sends this thread's reads to the scratch database (true) or the store (false). */
    static void useScratch(boolean on) {
        USE_SCRATCH.set(on);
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
