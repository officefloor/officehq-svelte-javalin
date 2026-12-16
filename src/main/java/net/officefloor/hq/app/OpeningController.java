package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The opening balances paste: lines of {@code name,period,amount}, each naming a person on the
 * sheet (by their name or an alias, as names are compared), a period on the sheet (by its name, case
 * ignored) and an amount of two decimals, 0.00 or more. Every line is checked first; any line that
 * fails refuses the whole paste, writing nothing. Otherwise, in order, each line's amount is added
 * to the person's carried figure for the period (OPENING_SET). A period closed or soft-closed
 * keeps the carried figures fixed when it was; the opening is kept and counts once it is reopened.
 */
public final class OpeningController {

    private OpeningController() {
    }

    /** An amount of exactly two decimals, 0.00 or more. */
    private static final Pattern AMOUNT = Pattern.compile("\\d+\\.\\d{2}");

    /** One checked line, ready to store. */
    private record Line(long personId, String person, long periodId, String period, BigDecimal amount) {
    }

    /** POST /api/sheets/{id}/openings/import with body {"text"}: returns {added, periods}. */
    public static void importOpenings(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        PasteRequest req = ctx.bodyAsClass(PasteRequest.class);
        String text = req == null || req.text() == null ? "" : req.text();
        List<String[]> raw = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (parts.length != 3) {
                throw new BadRequestResponse("each line needs a name, a period and an amount");
            }
            raw.add(parts);
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            // Lock the sheet's row so a close and the paste do not interleave.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            Map<String, Long> ids = new LinkedHashMap<>();
            Map<String, String> names = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY position, id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String key = PersonController.nameKey(rs.getString(2));
                        ids.putIfAbsent(key, rs.getLong(1));
                        names.putIfAbsent(key, rs.getString(2));
                    }
                }
            }
            // A line may name a person by an alias as well (aliases never equal a name).
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT a.alias, p.id, p.name FROM person_alias a JOIN person p ON p.id = a.person_id "
                            + "WHERE a.sheet_id = ? ORDER BY a.id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String key = PersonController.nameKey(rs.getString(1));
                        ids.putIfAbsent(key, rs.getLong(2));
                        names.putIfAbsent(key, rs.getString(3));
                    }
                }
            }
            Map<String, Long> periodIds = new LinkedHashMap<>();
            Map<String, String> periodNames = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM period WHERE sheet_id = ? ORDER BY from_date")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String key = PersonController.nameKey(rs.getString(2));
                        periodIds.putIfAbsent(key, rs.getLong(1));
                        periodNames.putIfAbsent(key, rs.getString(2));
                    }
                }
            }
            // Check every line before writing anything.
            List<Line> lines = new ArrayList<>();
            for (String[] parts : raw) {
                String key = PersonController.nameKey(parts[0]);
                if (key.isEmpty() || !ids.containsKey(key)) {
                    throw new BadRequestResponse("no one named " + parts[0].strip() + " is on the sheet");
                }
                String periodKey = PersonController.nameKey(parts[1]);
                if (periodKey.isEmpty() || !periodIds.containsKey(periodKey)) {
                    throw new BadRequestResponse("no period named " + parts[1].strip() + " is on the sheet");
                }
                String amount = parts[2].strip();
                if (!AMOUNT.matcher(amount).matches()) {
                    throw new BadRequestResponse("amount must be a number 0.00 or more with two decimals");
                }
                lines.add(new Line(ids.get(key), names.get(key), periodIds.get(periodKey), periodNames.get(periodKey),
                        new BigDecimal(amount).setScale(2)));
            }
            List<String> entries = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_opening (sheet_id, person_id, period_id, amount) VALUES (?, ?, ?, ?)")) {
                for (Line line : lines) {
                    ps.setString(1, sheet);
                    ps.setLong(2, line.personId());
                    ps.setLong(3, line.periodId());
                    ps.setBigDecimal(4, line.amount());
                    ps.addBatch();
                    entries.add(Audit.line("OPENING_SET", sheet, user, "name", line.person(),
                            "period", line.period(), "amount", line.amount().toPlainString()));
                }
                ps.executeBatch();
            }
            List<PeriodController.Period> periods = PeriodController.bySheet(c, sheet);
            Audit.commit(c, entries);
            ctx.json(new Imported(lines.size(), periods));
        }
    }

    /** Body of an opening balances paste: the pasted lines. */
    public record PasteRequest(String text) {
    }

    /** The result of a paste: how many lines went through, and all periods as stored. */
    public record Imported(int added, List<PeriodController.Period> periods) {
    }
}
