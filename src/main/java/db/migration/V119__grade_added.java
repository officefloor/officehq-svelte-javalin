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
 * Grades can be added to a sheet: a sheet's grades are A, B and C, then those in grade_added in the
 * order they were added (id order). A grade code is one to three capital letters, so every grade
 * column is widened to three characters and the checks tying grades to A, B or C are dropped.
 */
public class V119__grade_added extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String[]> drops = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc"
                        + " JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc"
                        + " ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME"
                        + " WHERE tc.CONSTRAINT_TYPE = 'CHECK' AND tc.TABLE_NAME IN ('PERSON_GRADE', 'RATE')"
                        + " AND UPPER(cc.CHECK_CLAUSE) LIKE '%GRADE%'");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                drops.add(new String[] {rs.getString(1), rs.getString(2)});
            }
        }
        try (Statement s = c.createStatement()) {
            for (String[] d : drops) {
                s.execute("ALTER TABLE \"" + d[0] + "\" DROP CONSTRAINT \"" + d[1] + "\"");
            }
            s.execute("ALTER TABLE person_grade ALTER COLUMN grade SET DATA TYPE VARCHAR(3)");
            s.execute("ALTER TABLE rate ALTER COLUMN grade SET DATA TYPE VARCHAR(3)");
            s.execute("ALTER TABLE rate_version ALTER COLUMN grade SET DATA TYPE VARCHAR(3)");
            s.execute("ALTER TABLE grade_retired ALTER COLUMN grade SET DATA TYPE VARCHAR(3)");
            s.execute("ALTER TABLE sheet ALTER COLUMN default_grade SET DATA TYPE VARCHAR(3)");
            s.execute("CREATE TABLE grade_added ("
                    + " id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),"
                    + " grade VARCHAR(3) NOT NULL,"
                    + " CONSTRAINT grade_added_unique UNIQUE (sheet_id, grade))");
        }
    }
}
