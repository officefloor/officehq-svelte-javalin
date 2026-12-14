package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Opening balances: amounts pasted as lines of name,period,amount, each adding to a person's carried
 * figure for a period. The person is found by name or alias, the period by name (both compared without
 * regard to case); the amount has two decimals and is 0.00 or more. Every line is checked first; any
 * error refuses the whole paste and nothing is written.
 */
public final class OpeningBalances {

    private OpeningBalances() {
    }

    /** The paste box: the text as pasted. */
    public record ImportForm(String text) {
    }

    /** What a paste reports: how many lines went through, and the sheet's periods after. */
    public record Imported(int set, List<PeriodController.Period> periods) {
    }

    private record Line(long personId, String personName, long periodId, String periodName, BigDecimal amount) {
    }

    public static void importOpenings(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        ImportForm form = ctx.bodyAsClass(ImportForm.class);
        String text = form == null || form.text() == null ? "" : form.text();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            List<Line> lines = new ArrayList<>();
            int number = 0;
            for (String raw : text.split("\\r?\\n")) {
                number++;
                if (raw.isBlank()) {
                    continue;
                }
                String[] parts = raw.split(",", -1);
                if (parts.length != 3) {
                    throw new BadRequestResponse("Line " + number + ": expected name,period,amount");
                }
                String name = parts[0].trim();
                Long personId = name.isEmpty() ? null : personId(c, sheet, name);
                if (personId == null) {
                    throw new BadRequestResponse("Line " + number + ": no person " + name + " on this sheet");
                }
                String periodText = parts[1].trim();
                Object[] period = period(c, sheet, periodText);
                if (period == null) {
                    throw new BadRequestResponse("Line " + number + ": no period " + periodText + " on this sheet");
                }
                String amount = parts[2].trim();
                if (!amount.matches("\\d{1,12}\\.\\d{2}")) {
                    throw new BadRequestResponse("Line " + number + ": an amount has two decimals and is 0.00 or more");
                }
                lines.add(new Line(personId, PersonController.person(c, sheet, personId).name(),
                        (Long) period[0], (String) period[1], new BigDecimal(amount)));
            }
            if (lines.isEmpty()) {
                throw new BadRequestResponse("No opening balances to import");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO opening_balance (sheet_id, person_id, period_id, amount) VALUES (?, ?, ?, ?)")) {
                for (Line line : lines) {
                    ps.setString(1, sheet);
                    ps.setLong(2, line.personId());
                    ps.setLong(3, line.periodId());
                    ps.setBigDecimal(4, line.amount());
                    ps.executeUpdate();
                    Audit.change("OPENING_SET", sheet, user, "name=" + line.personName(),
                            "period=" + line.periodName(), "amount=" + line.amount().setScale(2).toPlainString());
                }
            }
            ctx.json(new Imported(lines.size(), PeriodController.periods(c, sheet)));
        });
    }

    /** The id of the person on the sheet with this name or alias (compared as names are), or null. */
    private static Long personId(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        }
        return PersonAliases.personIdByAlias(c, sheet, name);
    }

    /** The id and name of the period on the sheet with this name (without regard to case), or null. */
    private static Object[] period(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM period WHERE sheet_id = ? AND LOWER(name) = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Object[] {rs.getLong(1), rs.getString(2)} : null;
            }
        }
    }

    /** Each person's opening balances for each period on the sheet, summed: period id to person id to amount. */
    static Map<Long, Map<Long, BigDecimal>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, Map<Long, BigDecimal>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT period_id, person_id, SUM(amount) FROM opening_balance WHERE sheet_id = ? GROUP BY period_id, person_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new HashMap<>()).put(rs.getLong(2), rs.getBigDecimal(3).setScale(2));
                }
            }
        }
        return out;
    }
}
