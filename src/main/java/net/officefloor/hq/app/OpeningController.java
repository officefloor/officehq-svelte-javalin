package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Opening balances: lines of {@code name,period,amount} pasted together. The name is a person on the
 * sheet by name or alias (compared without regard to case), the period one of the sheet's periods by
 * name (likewise), and the amount has two decimals and is 0.00 or more. Blank lines are skipped. Every
 * line is checked before anything is stored: any refused line (400 for a bad line or amount, 404 for an
 * unknown person or period) refuses the whole paste, which then stores and writes nothing.
 *
 * <p>Each line adds its amount to the person's opening figure for the period (stored in
 * {@code period_person_opening}), which is part of their carried figure for it, and writes
 * OPENING_SET, in paste order. An open period's carried figure includes it live; closing the period
 * fixes the carried figure with it; an opening pasted for a closed period is kept but leaves the
 * figure fixed at the close alone until the period is reopened. Answers how many lines went through.
 */
public final class OpeningController {

    private OpeningController() {
    }

    record Result(int imported) {
    }

    private record Line(PersonController.Person person, long periodId, String period, BigDecimal amount) {
    }

    /** POST /api/sheets/{id}/openings/import {text} — add each pasted line's opening balance. */
    public static void importOpenings(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        Object rawText = ctx.bodyAsClass(Map.class).get("text");
        List<String[]> raw = lines(rawText == null ? "" : rawText.toString());
        int count = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            List<Line> lines = new ArrayList<>();
            for (String[] f : raw) {
                PersonController.Person person = PersonController.findByName(c, sheet, PersonController.name(f[0]));
                if (person == null) {
                    throw new HttpResponseException(404, "no one on this sheet is named " + f[0].strip());
                }
                long periodId;
                String periodName;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM period WHERE sheet_id = ? AND LOWER(name) = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, f[1].strip().toLowerCase(Locale.ROOT));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new HttpResponseException(404, "no period on this sheet is named " + f[1].strip());
                        }
                        periodId = rs.getLong(1);
                        periodName = rs.getString(2);
                    }
                }
                lines.add(new Line(person, periodId, periodName, new BigDecimal(f[2])));
            }
            List<String> audit = new ArrayList<>();
            for (Line l : lines) {
                add(c, sheet, l.periodId(), l.person().id(), l.amount());
                audit.add(Audit.change("OPENING_SET", sheet, user, "name=" + l.person().name(), "period=" + l.period(),
                        "amount=" + ClaimController.money(l.amount())));
            }
            Audit.recordAndCommit(c, audit);
            return lines.size();
        });
        ctx.status(201).json(new Result(count));
    }

    /** Within the caller's transaction: add {@code amount} to the person's opening figure for the period. */
    static void add(Connection c, String sheet, long periodId, long personId, BigDecimal amount) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO period_person_opening t USING (VALUES (CAST(? AS BIGINT), CAST(? AS BIGINT))) s (period_id, person_id) "
                        + "ON t.period_id = s.period_id AND t.person_id = s.person_id "
                        + "WHEN MATCHED THEN UPDATE SET amount = t.amount + ? "
                        + "WHEN NOT MATCHED THEN INSERT (sheet_id, period_id, person_id, amount) VALUES (?, s.period_id, s.person_id, ?)")) {
            ps.setLong(1, periodId);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, amount);
            ps.setString(4, sheet);
            ps.setBigDecimal(5, amount);
            ps.executeUpdate();
        }
    }

    /** Each person's opening figure for the period, by person id (people with none are absent). */
    static Map<Long, BigDecimal> amounts(Connection c, long periodId) throws SQLException {
        Map<Long, BigDecimal> by = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, amount FROM period_person_opening WHERE period_id = ? ORDER BY person_id")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.put(rs.getLong(1), rs.getBigDecimal(2));
                }
            }
        }
        return by;
    }

    /** As {@link #amounts}, shown as money. */
    static Map<Long, String> openings(Connection c, long periodId) throws SQLException {
        Map<Long, String> by = new LinkedHashMap<>();
        for (Map.Entry<Long, BigDecimal> e : amounts(c, periodId).entrySet()) {
            by.put(e.getKey(), ClaimController.money(e.getValue()));
        }
        return by;
    }

    /** The pasted lines, each split into name, period and amount; refused when there are none or one is bad. */
    private static List<String[]> lines(String text) {
        List<String[]> lines = new ArrayList<>();
        int number = 0;
        for (String line : text.split("\\r?\\n|\\r")) {
            number++;
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (parts.length != 3) {
                throw new BadRequestResponse("line " + number + ": type name,period,amount");
            }
            String amount = parts[2].strip();
            if (!amount.matches("\\d{1,12}\\.\\d{2}")) {
                throw new BadRequestResponse("line " + number + ": the amount must have two decimals and be 0.00 or more");
            }
            if (parts[0].isBlank() || parts[1].isBlank()) {
                throw new BadRequestResponse("line " + number + ": a name and a period are required");
            }
            lines.add(new String[] {parts[0], parts[1], amount});
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        return lines;
    }
}
