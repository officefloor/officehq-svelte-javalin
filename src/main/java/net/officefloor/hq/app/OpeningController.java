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
 * Opening balances: lines of name,period,amount pasted onto a sheet. The name is a person on the
 * sheet by name or alias (as the person form matches names: trimmed, without regard to case), the
 * period a period on the sheet by name (without regard to case), the amount two decimals, 0.00 or
 * more. Every line is checked first; any error refuses the whole paste, storing and auditing
 * nothing. Blank lines are skipped; a paste with no lines is refused. Each line adds its amount to
 * the person's carried figure for that period (OPENING_SET name=&lt;name&gt; period=&lt;period&gt;
 * amount=&lt;amount&gt;, in paste order); a closed or soft-closed period's fixed figures stay as they
 * were fixed, the opening counting once it is fixed afresh.
 */
public final class OpeningController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+\\.\\d{2}");

    private OpeningController() {
    }

    record ImportInput(String text) {
    }

    record Imported(int added) {
    }

    /** A person's opening balance for a period: the sum of the amounts pasted for them. */
    record Opening(long personId, long periodId, String amount) {
    }

    private record Line(long personId, String person, long periodId, String period, BigDecimal amount) {
    }

    /** GET /api/sheets/{id}/openings -> [{personId, periodId, amount}]. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Opening> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, period_id, SUM(amount) FROM opening_balance WHERE sheet_id = ?"
                                + " GROUP BY person_id, period_id ORDER BY person_id, period_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Opening(rs.getLong(1), rs.getLong(2), ClaimController.money(rs.getBigDecimal(3))));
                }
            }
        }
        ctx.json(list);
    }

    /** POST /api/sheets/{id}/openings/import {text} -> {added}. Refused (400) when any line is bad. */
    public static void importOpenings(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        ImportInput in = ctx.bodyAsClass(ImportInput.class);
        String text = in == null || in.text() == null ? "" : in.text();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<Line> lines = new ArrayList<>();
                int n = 0;
                for (String raw : text.split("\\r?\\n|\\r")) {
                    n++;
                    if (raw.isBlank()) {
                        continue;
                    }
                    String[] f = raw.split(",", -1);
                    if (f.length != 3) {
                        throw new BadRequestResponse("line " + n + " must be name,period,amount");
                    }
                    String name = f[0].trim();
                    Long personId = name.isEmpty() ? null : PersonController.namedOrAliased(c, sheet, name);
                    if (personId == null) {
                        throw new BadRequestResponse("line " + n + ": no person named " + name + " on the sheet");
                    }
                    Map.Entry<Long, String> period = periodNamed(c, sheet, f[1].trim());
                    if (period == null) {
                        throw new BadRequestResponse("line " + n + ": no period named " + f[1].trim() + " on the sheet");
                    }
                    String amount = f[2].trim();
                    if (!AMOUNT.matcher(amount).matches()) {
                        throw new BadRequestResponse("line " + n + ": the amount must have two decimals, 0.00 or more");
                    }
                    lines.add(new Line(personId, PersonController.find(c, sheet, personId).name(), period.getKey(),
                            period.getValue(), new BigDecimal(amount)));
                }
                if (lines.isEmpty()) {
                    throw new BadRequestResponse("paste at least one line of name,period,amount");
                }
                int added = Audit.allOrNothing(() -> {
                    c.setAutoCommit(false);
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO opening_balance (sheet_id, person_id, period_id, amount) VALUES (?, ?, ?, ?)")) {
                        for (Line l : lines) {
                            ps.setString(1, sheet);
                            ps.setLong(2, l.personId());
                            ps.setLong(3, l.periodId());
                            ps.setBigDecimal(4, l.amount());
                            ps.executeUpdate();
                            Audit.record("OPENING_SET sheet=" + sheet + " by=" + user + " name=" + l.person()
                                    + " period=" + l.period() + " amount=" + ClaimController.money(l.amount()));
                        }
                        c.commit();
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                    return lines.size();
                });
                ctx.status(201).json(new Imported(added));
            }
        }
    }

    /** Each person's opening balance for a period, by person id (those with none absent). */
    static Map<Long, BigDecimal> openings(Connection c, String sheet, long periodId) throws SQLException {
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, SUM(amount) FROM opening_balance WHERE sheet_id = ? AND period_id = ? GROUP BY person_id")) {
            ps.setString(1, sheet);
            ps.setLong(2, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    totals.put(rs.getLong(1), rs.getBigDecimal(2));
                }
            }
        }
        return totals;
    }

    /** The id and stored name of the sheet's period of a name (without regard to case), or null. */
    private static Map.Entry<Long, String> periodNamed(Connection c, String sheet, String name) throws SQLException {
        if (name.isEmpty()) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Map.entry(rs.getLong(1), rs.getString(2)) : null;
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
