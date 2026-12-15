package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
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
 * Opening balances: pasted lines of name,period,amount, each adding its amount to the person's carried
 * figure for that period. Every line is checked before any is stored; one bad line refuses the paste.
 */
public final class OpeningController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+\\.\\d{2}");

    private OpeningController() {
    }

    record Paste(String sheet, String user, String text) {
    }

    private record Line(long personId, String personName, long periodId, String periodName, BigDecimal amount) {
    }

    /**
     * POST /api/openings/paste {sheet, user, text} -> {added}; refused (400) for a malformed line or an amount
     * that is not two decimals of 0.00 or more, and (409) for a name or period not on the sheet.
     */
    public static void paste(Context ctx) throws SQLException {
        Paste body = ctx.bodyAsClass(Paste.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        List<String[]> raw = new ArrayList<>();
        for (String line : (body.text() == null ? "" : body.text()).split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length != 3) {
                throw new BadRequestResponse("Each line must be name,period,amount");
            }
            if (!AMOUNT.matcher(f[2].trim()).matches()) {
                throw new BadRequestResponse("An amount must have two decimals and be 0.00 or more");
            }
            raw.add(f);
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,period,amount");
        }
        List<Line> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row, so pastes and closes on one sheet are taken one at a time.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                for (String[] f : raw) {
                    String name = f[0].trim();
                    Long personId = name.isEmpty() ? null : PersonController.findByNameOrAlias(c, sheet, name);
                    if (personId == null) {
                        throw new ConflictResponse("No person named " + name + " on this sheet");
                    }
                    String personName;
                    try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                throw new ConflictResponse("No person named " + name + " on this sheet");
                            }
                            personName = rs.getString(1);
                        }
                    }
                    long periodId;
                    String periodName;
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT id, name FROM period WHERE sheet_id = ? AND LOWER(name) = LOWER(?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, f[1].trim());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                throw new ConflictResponse("No period named " + f[1].trim() + " on this sheet");
                            }
                            periodId = rs.getLong(1);
                            periodName = rs.getString(2);
                        }
                    }
                    lines.add(new Line(personId, personName, periodId, periodName, new BigDecimal(f[2].trim())));
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO opening_balance (sheet_id, period_id, person_id, amount) VALUES (?, ?, ?, ?)")) {
                    for (Line l : lines) {
                        ps.setString(1, sheet);
                        ps.setLong(2, l.periodId());
                        ps.setLong(3, l.personId());
                        ps.setBigDecimal(4, l.amount());
                        ps.executeUpdate();
                    }
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
        for (Line l : lines) {
            Audit.record("OPENING_SET sheet=" + sheet + " by=" + user + " name=" + l.personName() + " period="
                    + l.periodName() + " amount=" + ClaimController.money(l.amount()));
        }
        ctx.json(Map.of("added", lines.size()));
    }

    /** Each person's opening balances for the period with these dates (by person id), added up. */
    static Map<Long, BigDecimal> ofPeriod(Connection c, String sheet, java.time.LocalDate from, java.time.LocalDate to)
            throws SQLException {
        Map<Long, BigDecimal> out = new java.util.LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT o.person_id, SUM(o.amount) FROM opening_balance o JOIN period q ON q.id = o.period_id"
                        + " WHERE q.sheet_id = ? AND q.from_date = ? AND q.to_date = ? GROUP BY o.person_id")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(from));
            ps.setDate(3, java.sql.Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getBigDecimal(2));
                }
            }
        }
        return out;
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
