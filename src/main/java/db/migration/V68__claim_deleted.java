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
 * A DRAFT claim can be deleted (DELETED) and, on the sheet-today it was deleted, restored to DRAFT.
 * The claim's status check is rebuilt with DELETED among the statuses it allows. The check was
 * declared inline (its name generated), so it is found by its clause and dropped in place — the
 * column is not rebuilt, which would leave the claim's as-of trigger bound to a copy of the table.
 */
public class V68__claim_deleted extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc "
                        + "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc ON tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA "
                        + "AND tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME "
                        + "WHERE UPPER(tc.TABLE_NAME) = 'CLAIM' AND UPPER(cc.CHECK_CLAUSE) LIKE '%STATUS%'");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        try (Statement s = c.createStatement()) {
            for (String name : names) {
                s.execute("ALTER TABLE claim DROP CONSTRAINT \"" + name.replace("\"", "\"\"") + "\"");
            }
            s.execute("ALTER TABLE claim ADD CONSTRAINT claim_status_check "
                    + "CHECK (status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'))");
        }
    }
}
