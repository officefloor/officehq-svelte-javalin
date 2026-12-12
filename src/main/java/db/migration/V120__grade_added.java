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
 * Grades can be added per sheet: a grade is A, B, C or a code of one to three capital letters added
 * to the sheet (grade_added, in the order added). The grade columns widen to three letters and lose
 * their A/B/C checks (the server checks a grade against the sheet's grades).
 */
public class V120__grade_added extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String[]> drops = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc"
                        + " JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc"
                        + " ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME"
                        + " WHERE tc.CONSTRAINT_TYPE = 'CHECK' AND tc.TABLE_NAME IN ('PERSON_GRADE', 'RATE', 'GRADE_TERMS')"
                        + " AND UPPER(cc.CHECK_CLAUSE) LIKE '%GRADE%'");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                drops.add(new String[] {rs.getString(1), rs.getString(2)});
            }
        }
        try (Statement s = c.createStatement()) {
            for (String[] d : drops) {
                s.execute("ALTER TABLE " + d[0] + " DROP CONSTRAINT \"" + d[1] + "\"");
            }
            for (String t : List.of("person_grade", "rate", "rate_version", "grade_terms", "grade_retired")) {
                s.execute("ALTER TABLE " + t + " ALTER COLUMN grade SET DATA TYPE VARCHAR(3)");
            }
            s.execute("ALTER TABLE sheet ALTER COLUMN default_grade SET DATA TYPE VARCHAR(3)");
            s.execute("CREATE TABLE grade_added ("
                    + " id       BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),"
                    + " grade    VARCHAR(3)   NOT NULL,"
                    + " UNIQUE (sheet_id, grade))");
        }
    }
}
