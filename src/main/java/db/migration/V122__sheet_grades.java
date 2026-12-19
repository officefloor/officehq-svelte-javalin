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
 * Grades can be added to a sheet: a code of one to three capital letters, kept after A, B and C (which
 * every sheet has) in the order they were added. Every grade column is widened to three letters and
 * loses its check that the grade is A, B or C.
 */
public class V122__sheet_grades extends BaseJavaMigration {

    private static final List<String[]> COLUMNS = List.of(
            new String[] {"PERSON", "GRADE"},
            new String[] {"PERSON_GRADE", "GRADE"},
            new String[] {"RATE", "GRADE"},
            new String[] {"RATE_VERSION", "GRADE"},
            new String[] {"RETIRED_GRADE", "GRADE"},
            new String[] {"SHEET", "DEFAULT_GRADE"});

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String[]> checks = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc "
                        + "JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA "
                        + "AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME "
                        + "WHERE tc.TABLE_SCHEMA = 'PUBLIC' AND tc.CONSTRAINT_TYPE = 'CHECK' "
                        + "AND UPPER(cc.CHECK_CLAUSE) LIKE '%GRADE%'");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                checks.add(new String[] {rs.getString(1), rs.getString(2)});
            }
        }
        try (Statement st = c.createStatement()) {
            for (String[] check : checks) {
                st.execute("ALTER TABLE \"" + check[0] + "\" DROP CONSTRAINT \"" + check[1] + "\"");
            }
            for (String[] col : COLUMNS) {
                st.execute("ALTER TABLE \"" + col[0] + "\" ALTER COLUMN \"" + col[1] + "\" SET DATA TYPE VARCHAR(3)");
            }
            st.execute("CREATE TABLE sheet_grade ("
                    + "sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id), "
                    + "grade VARCHAR(3) NOT NULL, "
                    + "seq BIGINT NOT NULL, "
                    + "PRIMARY KEY (sheet_id, grade))");
        }
    }
}
