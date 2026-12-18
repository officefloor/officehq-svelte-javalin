package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.Migrations;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * The terms that fix a claim's due-by are those in force on the day it was created (the sheet's today
 * then), not on its date. Each claim now keeps that day (created_on): for a claim already on a sheet, the
 * earliest day its history or log records for it (its date when neither has one). Every claim's due-by is
 * then worked out again with the terms in force on its created_on, over the sheet's holidays now; its
 * history rows carry the same due-by. The undo trigger is re-created around the change (see V97), so the
 * re-working is not itself an undoable change.
 */
public class V101__terms_on_created extends BaseJavaMigration {

    private record Row(long id, String sheet, long personId, LocalDate date, LocalDate created) {
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        try (Statement s = c.createStatement()) {
            s.execute("DROP TRIGGER claim_undo");
            s.execute("ALTER TABLE claim ADD COLUMN created_on DATE");
            String history = "(SELECT MIN(h.made_on) FROM claim_history h WHERE h.claim_id = claim.id "
                    + "AND h.made_on > DATE '0001-01-01')";
            String log = "(SELECT MIN(l.on_date) FROM claim_log l WHERE l.claim_id = claim.id)";
            s.execute("UPDATE claim SET created_on = COALESCE(LEAST(" + history + ", " + log + "), " + history + ", "
                    + log + ", claim_date)");
            s.execute("ALTER TABLE claim ALTER COLUMN created_on SET NOT NULL");
        }
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, person_id, claim_date, created_on FROM claim");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getDate(4).toLocalDate(),
                        rs.getDate(5).toLocalDate()));
            }
        }
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (PreparedStatement claim = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?");
             PreparedStatement history = c.prepareStatement("UPDATE claim_history SET due_by = ? WHERE claim_id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> days = holidays.computeIfAbsent(r.sheet(), s -> Migrations.holidays(c, s));
                Date dueBy = Date.valueOf(Migrations.dueBy(c, r.sheet(), r.personId(), r.date(), r.created(), days));
                claim.setDate(1, dueBy);
                claim.setLong(2, r.id());
                claim.executeUpdate();
                history.setDate(1, dueBy);
                history.setLong(2, r.id());
                history.executeUpdate();
            }
        }
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL "
                    + "'net.officefloor.hq.app.UndoTrigger'");
        }
    }
}
