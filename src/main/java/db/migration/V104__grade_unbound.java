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
 * Drops the checks binding a stored grade to A, B or C (on rate and person_grade) and widens the
 * stored grades to three letters: a sheet may add
 * grades of its own (see {@code V103__grade_added.sql}), which the server checks against the sheet.
 */
public class V104__grade_unbound extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String[]> drop = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc "
                        + "JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA "
                        + "AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME "
                        + "WHERE tc.TABLE_SCHEMA = 'PUBLIC' AND tc.CONSTRAINT_TYPE = 'CHECK' "
                        + "AND tc.TABLE_NAME IN ('RATE', 'PERSON_GRADE') AND UPPER(cc.CHECK_CLAUSE) LIKE '%GRADE%'");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                drop.add(new String[] {rs.getString(1), rs.getString(2)});
            }
        }
        try (Statement st = c.createStatement()) {
            for (String[] d : drop) {
                st.execute("ALTER TABLE PUBLIC.\"" + d[0] + "\" DROP CONSTRAINT \"" + d[1] + "\"");
            }
            for (String table : List.of("rate", "rate_version", "person_grade")) {
                st.execute("ALTER TABLE " + table + " ALTER COLUMN grade SET DATA TYPE VARCHAR(3)");
            }
        }
    }
}
