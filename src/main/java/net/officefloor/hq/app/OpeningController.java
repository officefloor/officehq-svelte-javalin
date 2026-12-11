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
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Opening balances: pasted lines of {@code name,period,amount} — a person on the sheet by name or
 * alias (regardless of case), a period on the sheet by name (regardless of case) and an amount of
 * 0.00 or more with at most two decimals. Every line is checked first; any error refuses the whole
 * paste, storing nothing and writing no audit record. Each line adds its amount to the person's
 * opening balance for the period, which is part of their carried figure for it (a closed or
 * soft-closed period keeps the carried figure fixed when it was closed).
 */
public final class OpeningController {

    private static final int MAX_LINES = 1000;

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private OpeningController() {
    }

    /** Body of POST /api/sheets/{id}/openings. */
    public record OpeningRequest(String text) {
    }

    /** A paste done: how many lines went through. */
    public record Imported(int added) {
    }

    private record Line(String name, String period, BigDecimal amount) {
    }

    private record Target(long personId, String name, long periodId, String period, BigDecimal amount) {
    }

    /** POST /api/sheets/{id}/openings — add every pasted line's opening balance, or none. */
    public static void paste(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        OpeningRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(OpeningRequest.class);
        List<Line> lines = parse(body == null ? null : body.text());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                SheetController.today(c, sheet); // refuses an unknown sheet
                List<Target> targets = new ArrayList<>();
                for (Line line : lines) {
                    Long personId = PersonController.findByNameOrAlias(c, sheet, line.name());
                    if (personId == null) {
                        throw new ConflictResponse("No one named " + line.name() + " is on the sheet");
                    }
                    Object[] period = period(c, sheet, line.period());
                    if (period == null) {
                        throw new ConflictResponse("No period named " + line.period() + " is on the sheet");
                    }
                    targets.add(new Target(personId, personName(c, personId), (Long) period[0], (String) period[1],
                            line.amount()));
                }
                List<String> audit = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period_opening (sheet_id, period_id, person_id, amount) VALUES (?, ?, ?, ?)")) {
                    for (Target t : targets) {
                        ps.setString(1, sheet);
                        ps.setLong(2, t.periodId());
                        ps.setLong(3, t.personId());
                        ps.setBigDecimal(4, t.amount());
                        ps.executeUpdate();
                        audit.add(Audit.entry("OPENING_SET", sheet, user, "name=" + t.name(), "period=" + t.period(),
                                "amount=" + t.amount().toPlainString()));
                    }
                }
                Audit.commitAndRecord(c, audit);
                ctx.status(201).json(new Imported(targets.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The pasted lines, each checked; blank lines are skipped. */
    private static List<Line> parse(String text) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("Paste at least one line of name,period,amount");
        }
        List<Line> lines = new ArrayList<>();
        int number = 0;
        for (String raw : text.split("\\r?\\n")) {
            number++;
            if (raw.isBlank()) {
                continue;
            }
            String[] f = raw.split(",", -1);
            if (f.length != 3) {
                throw new BadRequestResponse("Line " + number + " is not name,period,amount");
            }
            String name = f[0].trim();
            String period = f[1].trim();
            String amount = f[2].trim();
            if (name.isEmpty()) {
                throw new BadRequestResponse("Line " + number + " has no name");
            }
            if (period.isEmpty()) {
                throw new BadRequestResponse("Line " + number + " has no period");
            }
            if (!AMOUNT.matcher(amount).matches() || amount.length() > 15) {
                throw new BadRequestResponse("Line " + number + ": an amount is 0.00 or more, with at most two decimals");
            }
            lines.add(new Line(name, period, new BigDecimal(amount).setScale(2)));
            if (lines.size() > MAX_LINES) {
                throw new BadRequestResponse("At most " + MAX_LINES + " lines can be pasted at once");
            }
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,period,amount");
        }
        return lines;
    }

    /** The id and name of the sheet's period of this name (regardless of case); null when none. */
    private static Object[] period(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM period WHERE sheet_id = ? AND name_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name.toLowerCase(Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Object[] {rs.getLong(1), rs.getString(2)} : null;
            }
        }
    }

    private static String personName(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }
}
