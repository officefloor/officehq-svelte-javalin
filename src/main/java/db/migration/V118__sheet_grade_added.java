package db.migration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Grades can be added to a sheet: a grade is a code of one to three capital letters. Every sheet has
 * A, B and C; the grades added to it are kept in sheet_grade, listed after them in the order they
 * were added. The grade columns are widened to three letters and lose their CHECK on A, B or C (the
 * server checks a grade against the sheet's grades).
 */
public class V118__sheet_grade_added extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String[]> checks = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc"
                        + " JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA"
                        + " AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME"
                        + " WHERE tc.CONSTRAINT_TYPE = 'CHECK' AND tc.TABLE_SCHEMA = CURRENT_SCHEMA"
                        + " AND UPPER(cc.CHECK_CLAUSE) LIKE '%GRADE%'")) {
            while (rs.next()) {
                checks.add(new String[] { rs.getString(1), rs.getString(2) });
            }
        }
        try (Statement st = c.createStatement()) {
            for (String[] check : checks) {
                st.execute("ALTER TABLE \"" + check[0] + "\" DROP CONSTRAINT \"" + check[1] + "\"");
            }
            for (String table : List.of("person", "person_grade", "rate", "rate_version", "sheet_grade_terms",
                    "sheet_grade_retired")) {
                st.execute("ALTER TABLE " + table + " ALTER COLUMN grade SET DATA TYPE VARCHAR(3)");
            }
            st.execute("ALTER TABLE sheet ALTER COLUMN default_grade SET DATA TYPE VARCHAR(3)");
            st.execute("CREATE TABLE sheet_grade ("
                    + " id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),"
                    + " grade VARCHAR(3) NOT NULL,"
                    + " by_user VARCHAR(255) NOT NULL,"
                    + " CONSTRAINT sheet_grade_once UNIQUE (sheet_id, grade))");
        }
    }
}
