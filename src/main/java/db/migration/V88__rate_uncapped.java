package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * A grade's rate is no longer capped at 100.00: it is any percent of 0.00 or more with up to eight
 * whole digits and two decimals. The rate's inline check (its name generated) is found by its clause
 * and dropped, and the rate columns are widened; the as-of triggers are re-created around the change
 * (see V84).
 */
public class V88__rate_uncapped extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc "
                        + "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc ON tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA "
                        + "AND tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME "
                        + "WHERE UPPER(tc.TABLE_NAME) = 'RATE' AND UPPER(cc.CHECK_CLAUSE) LIKE '%PCT%'");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        try (Statement s = c.createStatement()) {
            for (String name : names) {
                s.execute("ALTER TABLE rate DROP CONSTRAINT \"" + name.replace("\"", "\"\"") + "\"");
            }
            s.execute("DROP TRIGGER rate_undo");
            s.execute("DROP TRIGGER rate_version_undo");
            s.execute("ALTER TABLE rate ALTER COLUMN pct SET DATA TYPE DECIMAL(10, 2)");
            s.execute("ALTER TABLE rate_version ALTER COLUMN pct SET DATA TYPE DECIMAL(10, 2)");
            s.execute("ALTER TABLE rate_history ALTER COLUMN pct SET DATA TYPE DECIMAL(10, 2)");
            s.execute("ALTER TABLE rate ADD CONSTRAINT rate_pct_check CHECK (pct >= 0)");
            s.execute("CREATE TRIGGER rate_undo AFTER INSERT, UPDATE, DELETE ON rate FOR EACH ROW "
                    + "CALL 'net.officefloor.hq.app.UndoTrigger'");
            s.execute("CREATE TRIGGER rate_version_undo AFTER INSERT, UPDATE, DELETE ON rate_version FOR EACH ROW "
                    + "CALL 'net.officefloor.hq.app.UndoTrigger'");
        }
    }
}
