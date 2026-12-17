package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Opening balances: pasted lines of {@code name,period,amount}, for a person on the sheet (by name
 * or alias, trimmed and without regard to case), a period on the sheet (by name, likewise) and an
 * amount of two decimals, 0.00 or more. Blank lines are skipped. Every line is checked first; any
 * error refuses the whole paste, which then changes and writes nothing. Each line adds its amount to
 * the person's opening for the period, a part of their carried figure for it (OPENING_SET). An
 * opening moves none of the rollup's figures.
 */
public final class OpeningController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+\\.\\d{2}");

    private OpeningController() {
    }

    private record Line(long personId, String person, long periodId, String period, BigDecimal amount) {
    }

    /** POST /api/sheets/{id}/openings/import — body {@code {"text": ...}}; answers {@code {"added": n}}. */
    public static void importOpenings(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        ImportRequest body = ctx.bodyAsClass(ImportRequest.class);
        String text = body == null || body.text() == null ? "" : body.text();
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                List<Line> lines = new ArrayList<>();
                String[] raw = text.split("\\r?\\n", -1);
                for (int i = 0; i < raw.length; i++) {
                    if (raw[i].isBlank()) {
                        continue;
                    }
                    try {
                        lines.add(check(c, sheet, raw[i]));
                    } catch (BadRequestResponse e) {
                        throw new BadRequestResponse("Line " + (i + 1) + ": " + e.getMessage());
                    }
                }
                if (lines.isEmpty()) {
                    throw new BadRequestResponse("Paste at least one line of name,period,amount.");
                }
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO period_opening (sheet_id, period_id, person_id, amount, by_user) VALUES (?, ?, ?, ?, ?)")) {
                        for (Line l : lines) {
                            ps.setString(1, sheet);
                            ps.setLong(2, l.periodId());
                            ps.setLong(3, l.personId());
                            ps.setBigDecimal(4, l.amount());
                            ps.setString(5, user);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                for (Line l : lines) {
                    Audit.change("OPENING_SET", sheet, user, "name=" + l.person(), "period=" + l.period(),
                            "amount=" + ClaimController.money(l.amount()));
                }
                ctx.status(201).json(Map.of("added", lines.size()));
            }
        }
    }

    private static Line check(Connection c, String sheet, String raw) throws SQLException {
        String[] parts = raw.split(",", -1);
        if (parts.length != 3) {
            throw new BadRequestResponse("Enter the line as name,period,amount.");
        }
        String name = parts[0].trim();
        String periodName = parts[1].trim();
        String amount = parts[2].trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter a name.");
        }
        Object[] match = PersonController.findByNameOrAlias(c, sheet, name);
        if (match == null) {
            throw new BadRequestResponse("No one named " + name + " is on the sheet.");
        }
        if (periodName.isEmpty()) {
            throw new BadRequestResponse("Enter a period.");
        }
        long periodId;
        String period;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, periodName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("There is no period named " + periodName + " on the sheet.");
                }
                periodId = rs.getLong(1);
                period = rs.getString(2);
            }
        }
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("Enter the amount with two decimals, 0.00 or more.");
        }
        return new Line((Long) match[0], (String) match[1], periodId, period, new BigDecimal(amount));
    }

    public record ImportRequest(String text) {
    }
}
