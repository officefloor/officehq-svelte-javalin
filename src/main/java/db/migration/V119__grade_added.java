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
 * Grades can be added to a sheet: a grade is a code of one to three capital letters. A, B and C are every
 * sheet's grades; {@code grade} holds the ones added to a sheet, in the order they were added. The grade
 * columns are widened to three letters and lose their A/B/C checks (the server checks a grade is the sheet's).
 */
public class V119__grade_added extends BaseJavaMigration {

    private static final String[][] COLUMNS = {
        {"PERSON", "GRADE"}, {"PERSON_GRADE", "GRADE"}, {"RATE", "GRADE"}, {"GRADE_TERMS", "GRADE"},
        {"RATE_VERSION", "GRADE"}, {"RATE_LOG", "GRADE"}, {"GRADE_LOG", "GRADE"}, {"GRADE_RETIRED", "GRADE"},
        {"SHEET", "DEFAULT_GRADE"},
    };

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String[]> checks = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc"
                        + " JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA"
                        + " AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME"
                        + " WHERE tc.CONSTRAINT_TYPE = 'CHECK' AND tc.TABLE_SCHEMA = SCHEMA()"
                        + " AND UPPER(cc.CHECK_CLAUSE) LIKE '%GRADE%'");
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
                st.execute("ALTER TABLE " + col[0] + " ALTER COLUMN " + col[1] + " SET DATA TYPE VARCHAR(3)");
            }
            st.execute("CREATE TABLE grade ("
                    + " id       BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),"
                    + " grade    VARCHAR(3)   NOT NULL,"
                    + " UNIQUE (sheet_id, grade))");
        }
    }
}
