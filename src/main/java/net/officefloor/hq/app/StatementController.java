package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * A person's statements. Taking one records the person's due-total at that moment and binds each of
 * their counting claims (OPEN or SETTLED) to the figure it has then; their other claims are left
 * unbound (live). The figure bound is the claim's due as shown then: its floored rate figure plus the late charge on it; a bound claim shows
 * and totals it as it is (its late charge no longer follows the sheet's today) until the statement is cancelled.
 */
public final class StatementController {

    private StatementController() {
    }

    record TakeStatement(String sheet, String user, String asof) {
    }

    /** A person's statements as the screen shows them: how many, the last one's due-total and date, and a line
     *  per statement still standing, oldest first by its date: "<statement date> <due-total>". */
    record Summary(int count, String dueTotal, String date, List<String> lines) {
        Summary(int count, String dueTotal, String date) {
            this(count, dueTotal, date, List.of());
        }
    }

    private record Row(long id, BigDecimal amount, LocalDate date, String status, BigDecimal settledDue,
            boolean stated, BigDecimal statedDue, LocalDate roundDate, LocalDate dueBy, boolean deferred, boolean held) {
        /** Whether the claim counts in the statement: as in every live total, an OPEN claim of a retired
         *  person does not, unless an earlier statement binds it (a hold takes nothing out); a deferred claim does not
         *  and is left unbound. */
        boolean counts(Holds held) {
            return !deferred && Rollup.countsLive(status, stated, date, held);
        }
    }

    /**
     * POST /api/people/{id}/statement {sheet, user, asof?} -> the person's statement summary. With an as-of date
     * (on or before the sheet's today, and not before the person was added) the statement is taken as of it:
     * see {@link #takeAsOf}.
     */
    public static void take(Context ctx) throws SQLException {
        long personId = ctx.pathParamAsClass("id", Long.class).get();
        TakeStatement body = ctx.bodyAsClass(TakeStatement.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String asofText = trimmed(body.asof());
        if (!asofText.isEmpty()) {
            LocalDate asof;
            try {
                asof = LocalDate.parse(asofText);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("The statement date must be a date (YYYY-MM-DD)");
            }
            takeAsOf(sheet, user, personId, asof);
            ctx.json(summary(sheet, personId));
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, grade FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    name = rs.getString(1);
                }
            }
            LocalDate today;
            try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such sheet");
                    }
                    today = rs.getDate(1).toLocalDate();
                }
            }
            Grades grades = Grades.of(c, personId, sheet);
            Holds held = Holds.liveOf(c, personId);
            List<Row> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.id, c.amount, c.claim_date, c.status, c.settled_due, c.stated, c.stated_due, " + Rollup.ROUND_DATE
                            + ", c.due_by, " + Rollup.DEFERRED + ", c.held FROM claim c WHERE c.person_id = ? AND c.sheet_id = ? ORDER BY c.id FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.add(new Row(rs.getLong(1), rs.getBigDecimal(2), rs.getDate(3).toLocalDate(),
                                rs.getString(4), rs.getBigDecimal(5), rs.getBoolean(6), rs.getBigDecimal(7), rs.getDate(8).toLocalDate(), rs.getDate(9).toLocalDate(), rs.getBoolean(10), rs.getBoolean(11)));
                    }
                }
            }
            // The due-total as the screen shows it: the sum of the counting claims' figures; n/a (null)
            // when the grade in force on today has no rate and no counting claim has a figure.
            boolean rateToday = ClaimController.dueNow(c, sheet, grades.on(today), today, BigDecimal.ONE, RoundingMode.HALF_EVEN, null) != null;
            boolean kept = false;
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            int count = 0;
            // The statement binds each claim's due as shown today, late charge included: while bound, it no
            // longer follows the sheet's today.
            Rollup.Late late = Rollup.Late.of(c, sheet);
            Rollup.Policy policy = Rollup.Policy.of(c, sheet);
            LocalDate latest = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = ?, stated_due = ? WHERE id = ?")) {
                for (Row r : rows) {
                    BigDecimal figure = null;
                    if (r.counts(held)) {
                        count++;
                        if (latest == null || r.date().isAfter(latest)) {
                            latest = r.date();
                        }
                        RoundingMode mode = policy.mode(r.roundDate());
                        figure = figureOf(c, sheet, grades.on(r.date()), r, mode);
                        if (figure != null) {
                            kept = true;
                            // the figure as shown: a live one takes its late charge (and the floor) by today, and
                            // is bound so; a figure already bound or settled stays as it is
                            if (r.settledDue() == null && !Rollup.boundBy(r.status(), r.stated())) {
                                figure = late.liveDue(r.id(), figure, r.amount(), Rollup.floor(c, sheet, r.date()), r.status(), r.dueBy(), r.date(), grades.on(r.date()), mode);
                            }
                            total = total.add(figure);
                        }
                    }
                    ps.setBoolean(1, r.counts(held));
                    ps.setBigDecimal(2, figure);
                    ps.setLong(3, r.id());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            ClaimLog.versionPerson(c, sheet, personId);
            // the parts of shared claims move between their holders' due-totals, as the screen shows them
            BigDecimal moved = Rollup.shareMoves(c, sheet).get(personId);
            if (moved != null) {
                total = total.add(moved);
                kept = true;
            }
            BigDecimal dueTotal = rateToday || kept ? Rollup.capped(total, Rollup.capFor(c, sheet, personId, latest)) : null;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, taken_on, due_total, claims) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setDate(3, Date.valueOf(today));
                ps.setBigDecimal(4, dueTotal);
                ps.setInt(5, count);
                ps.executeUpdate();
            }
            Audit.record("STATEMENT sheet=" + sheet + " by=" + user + " name=" + name
                    + " due-total=" + shown(dueTotal) + " claims=" + count);
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(summary(sheet, personId));
    }

    /**
     * POST /api/people/{id}/unstate {sheet, user} -> the person's statement summary. Only a steward cancels
     * a person's last statement: the claims it bound become live again (a figure an earlier statement bound
     * is not restored), and the statement before it, if any, becomes the last one.
     */
    public static void cancel(Context ctx) throws SQLException {
        long personId = ctx.pathParamAsClass("id", Long.class).get();
        TakeStatement body = ctx.bodyAsClass(TakeStatement.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    name = rs.getString(1);
                }
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("Only a steward can cancel a statement");
            }
            long statementId;
            BigDecimal dueTotal;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, due_total FROM statement WHERE sheet_id = ? AND person_id = ? ORDER BY carried_rank, id DESC LIMIT 1 FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("This person has no statement to cancel");
                    }
                    statementId = rs.getLong(1);
                    dueTotal = rs.getBigDecimal(2);
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE id = ?")) {
                ps.setLong(1, statementId);
                ps.executeUpdate();
            }
            // The last statement bound every claim of the person still bound: they all become live.
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND sheet_id = ? AND stated")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            ClaimLog.versionPerson(c, sheet, personId);
            Audit.record("STATEMENT_CANCELLED sheet=" + sheet + " by=" + user + " name=" + name
                    + " due-total=" + shown(dueTotal));
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(summary(sheet, personId));
    }

    /**
     * Take the person's statement as of {@code asof}: it binds their claims that counted at the end of that day to
     * their figures as they stood then (every change made while the sheet's today was on or before it counts, no
     * later one does, and the day stands in for the sheet's today in every figure); every other claim of theirs is
     * left unbound. Its due-total is that day's. Refused (409), writing nothing, for a day after the sheet's today
     * or before the person was added.
     */
    private static void takeAsOf(String sheet, String user, long personId, LocalDate asof) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    name = rs.getString(1);
                }
            }
            LocalDate today = SheetController.today(sheet);
            if (asof.isAfter(today)) {
                c.rollback();
                throw new ConflictResponse("A statement cannot be taken as of a date after the sheet's today");
            }
            if (!AsOf.personExisted(c, sheet, personId, asof)) {
                c.rollback();
                throw new ConflictResponse("This person was not on the sheet on that date");
            }
            DatedSettings dated = DatedSettings.asOf(c, sheet, asof);
            Rollup.Late late = Rollup.Late.of(c, sheet, asof, dated);
            Rollup.Policy policy = AsOf.policy(c, sheet, asof);
            List<Rollup.Rate> rates = AsOf.rates(c, sheet, asof);
            Grades grades = AsOf.grades(c, sheet, personId, asof);
            Holds held = AsOf.holds(c, personId, asof);
            java.util.Map<Long, AsOf.Claim> then = AsOf.claims(c, sheet, personId, asof);
            java.util.Map<Long, LocalDate> roundDates = AsOf.roundDates(c, sheet, personId);
            boolean rateThen = Rollup.rateOn(rates, grades.on(asof), asof) != null;
            boolean kept = false;
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            int count = 0;
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM claim WHERE person_id = ? AND sheet_id = ? ORDER BY id FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                }
            }
            LocalDate latest = null;
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET stated = ?, stated_due = ? WHERE id = ?")) {
                for (long id : ids) {
                    AsOf.Claim r = then.get(id);
                    boolean counts = r != null && !r.deferred(asof)
                            && Rollup.countsLive(r.status(), r.stated(), r.date(), held);
                    BigDecimal figure = null;
                    if (counts) {
                        count++;
                        if (latest == null || r.date().isAfter(latest)) {
                            latest = r.date();
                        }
                        RoundingMode mode = policy.mode(roundDates.getOrDefault(id, r.date()));
                        figure = r.settledDue() != null ? r.settledDue()
                                : Rollup.boundBy(r.status(), r.stated()) ? r.statedDue()
                                : Rollup.dueOn(rates, grades.on(r.date()), r.date(), r.amount(), mode, id);
                        if (figure != null) {
                            kept = true;
                            if (r.settledDue() == null && !Rollup.boundBy(r.status(), r.stated())) {
                                figure = late.liveDue(id, figure, r.amount(), dated.floorOn(r.date()), r.status(), r.dueBy(), r.date(), grades.on(r.date()), mode);
                            }
                            total = total.add(figure);
                        }
                    }
                    ps.setBoolean(1, counts);
                    ps.setBigDecimal(2, figure);
                    ps.setLong(3, id);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            ClaimLog.versionPerson(c, sheet, personId);
            BigDecimal dueTotal = rateThen || kept ? Rollup.capped(total, Rollup.capOn(dated, latest)) : null;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, taken_on, due_total, claims, asof) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setDate(3, Date.valueOf(today));
                ps.setBigDecimal(4, dueTotal);
                ps.setInt(5, count);
                ps.setDate(6, Date.valueOf(asof));
                ps.executeUpdate();
            }
            Audit.record("STATEMENT sheet=" + sheet + " by=" + user + " name=" + name
                    + " due-total=" + shown(dueTotal) + " claims=" + count + " asof=" + asof);
            rollup.audit(c, sheet, user);
            c.commit();
        }
    }

    /** A claim's figure now: its settled due, else its bound figure, else live; null when it has none. */
    private static BigDecimal figureOf(Connection c, String sheet, String grade, Row r, RoundingMode mode) throws SQLException {
        if (r.settledDue() != null) {
            return r.settledDue();
        }
        if (Rollup.boundBy(r.status(), r.stated())) {
            return r.statedDue();
        }
        return ClaimController.dueNow(c, sheet, grade, r.date(), r.amount(), mode, r.id());
    }

    /**
     * Carry the statements of person {@code from} to person {@code into} on sheet {@code toSheet} (a merge, or a
     * transfer; {@code from == into} for a person transferred on their own). The receiving person's count becomes
     * their own plus the other's; their last statement stays theirs, or, having none, becomes the other's.
     */
    static void carry(Connection c, long from, long into, String toSheet) throws SQLException {
        int offset = 0;
        if (from != into) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT MAX(carried_rank) FROM statement WHERE person_id = ?")) {
                ps.setLong(1, into);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getObject(1) != null) {
                        offset = rs.getInt(1) + 1;
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE statement SET person_id = ?, sheet_id = ?, carried_rank = carried_rank + ? WHERE person_id = ?")) {
            ps.setLong(1, into);
            ps.setString(2, toSheet);
            ps.setInt(3, offset);
            ps.setLong(4, from);
            ps.executeUpdate();
        }
    }

    /** The person's statement summary. */
    static Summary summary(String sheet, long personId) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT COALESCE(asof, taken_on), due_total, (SELECT COUNT(*) FROM statement s2 WHERE s2.person_id = s.person_id) "
                                + "FROM statement s WHERE sheet_id = ? AND person_id = ? ORDER BY carried_rank, id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Summary(0, null, null);
                }
                return new Summary(rs.getInt(3), shown(rs.getBigDecimal(2)), rs.getDate(1).toLocalDate().toString(),
                        lines(c, sheet, personId));
            }
        }
    }

    /** The person's statement lines, oldest first by statement date (its as-of date, else the day it was taken):
     *  "<statement date> <due-total>". Statements a merge or transfer brought over sort among them by date. */
    private static List<String> lines(Connection c, String sheet, long personId) throws SQLException {
        List<String> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(asof, taken_on) d, due_total FROM statement WHERE sheet_id = ? AND person_id = ? ORDER BY d, id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getDate(1).toLocalDate() + " " + shown(rs.getBigDecimal(2)));
                }
            }
        }
        return list;
    }

    /** A due-total as shown: two decimals, or n/a. */
    static String shown(BigDecimal total) {
        return total == null ? "n/a" : ClaimController.money(total);
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
