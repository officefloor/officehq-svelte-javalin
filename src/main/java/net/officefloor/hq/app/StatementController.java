package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Statements taken for a person. Taking one records the person's due-total at that moment and binds
 * every claim of theirs that counts (see PersonController.countsLive: an OPEN claim of a person whose retirement date today has reached does not, unless already bound) to the due it shows then, late charge and floor included (a claim already bound keeps its bound figure); a claim that does
 * not count is unbound. A bound claim shows and totals its bound figure, whatever later rate or grade
 * changes, or a later sheet's today, would make it, until the person's next statement. A settled claim's fixed figure is
 * unaffected.
 */
public final class StatementController {

    private StatementController() {
    }

    /**
     * A person's statements as the front end sees them: how many, the last one's due-total and date, and
     * every statement standing in their place among the person's statements (by seq, then id), so
     * the last line is the last statement.
     */
    public record Summary(long count, String statedTotal, String date, List<Line> lines) {
        static final Summary NONE = new Summary(0, null, null, List.of());
    }

    /** One statement standing: its date (YYYY-MM-DD) and due-total (two decimals, or n/a). */
    public record Line(String date, String dueTotal) {
    }

    /** A statement's optional date: blank takes it now; else a date on or before the sheet's today. */
    public record StatementBody(String asOf) {
    }

    /**
     * A statement's figures: each counting claim's bound figure by claim id (null: n/a), how many
     * counted, and the due-total (null: n/a).
     */
    private record Taken(Map<Long, BigDecimal> bound, int count, BigDecimal dueTotal) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement — take a statement; answers the person. With a
     * date ({@code asOf}), the statement is taken as the sheet stood at the end of that date (see
     * {@link History#asOf}): its claims that counted then are bound to their figures then, every other
     * claim of theirs is unbound, and the statement's date is that date. A date after the sheet's today
     * is refused (400), as is a person the sheet did not have then (409).
     */
    public static void take(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        StatementBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(StatementBody.class);
        String raw = body == null || body.asOf() == null ? "" : body.asOf().trim();
        LocalDate asOf = null;
        if (!raw.isEmpty()) {
            try {
                asOf = LocalDate.parse(raw);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("the statement date is not a date");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet);
                if (asOf != null && asOf.isAfter(today)) {
                    throw new BadRequestResponse("a statement may not be taken as of a date after the sheet's today");
                }
                // Lock the person's row, so two statements of the same person follow one another.
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such person");
                        }
                        name = rs.getString(1);
                    }
                }
                Taken taken;
                if (asOf == null) {
                    taken = figures(c, sheet, personId, today);
                } else {
                    try (History.AsOf then = History.asOf(sheet, asOf)) {
                        if (!exists(then.connection(), sheet, personId)) {
                            throw new ConflictResponse("the person was not on the sheet on that date");
                        }
                        taken = figures(then.connection(), sheet, personId, asOf);
                    }
                }
                List<Long> ids = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ids.add(rs.getLong(1));
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET stated = ?, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                    for (long id : ids) {
                        ps.setBoolean(1, taken.bound().containsKey(id));
                        ps.setBigDecimal(2, taken.bound().get(id));
                        ps.setLong(3, id);
                        ps.setString(4, sheet);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO statement (sheet_id, person_id, due_total, claim_count, statement_date, taken_by) "
                                + "VALUES (?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setBigDecimal(3, taken.dueTotal());
                    ps.setInt(4, taken.count());
                    ps.setDate(5, Date.valueOf(asOf == null ? today : asOf));
                    ps.setString(6, user);
                    ps.executeUpdate();
                }
                Audit.record("STATEMENT sheet=" + sheet + " by=" + user + " name=" + name
                        + " due-total=" + (taken.dueTotal() == null ? "n/a" : taken.dueTotal().toPlainString())
                        + " claims=" + taken.count() + (asOf == null ? "" : " asof=" + asOf));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(PersonController.person(c, sheet, personId));
        }
    }

    private static boolean exists(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * A statement's figures for the person as the connection sees the sheet, with the sheet's today
     * given: every claim of theirs that counts (see PersonController.countsLive) with the figure it has.
     */
    private static Taken figures(Connection c, String sheet, long personId, LocalDate today) throws SQLException {
        List<PersonController.GradeFrom> grades = PersonController.grades(c, sheet, personId);
        List<PersonController.Hold> holds = PersonController.holdsByPerson(c, sheet)
                .getOrDefault(personId, List.of());
        boolean retired = PersonController.retiredOn(c, sheet, today).contains(personId);
        Map<String, List<Rate>> rates = ratesByGrade(c, sheet);
        SettingsController.Dated floor = SettingsController.floor(c, sheet);
        Late late = late(c, sheet);
        long total = 0; // in cents
        boolean kept = false;
        int count = 0;
        Map<Long, BigDecimal> bound = new HashMap<>();
        LocalDate latest = null; // the date of the person's latest claim that counts: its cap is the person's
        for (ClaimController.Claim claim : ClaimController.claimsByPerson(c, sheet).getOrDefault(personId, List.of())) {
            if (!PersonController.countsLive(claim, holds, retired)) {
                continue;
            }
            count++;
            LocalDate on = LocalDate.parse(claim.date());
            latest = latest == null || on.isAfter(latest) ? on : latest;
            // The statement binds the due as shown (floor, then late charge); a claim already bound keeps its figure.
            BigDecimal shown = due(claim, ratesFor(rates, grades, LocalDate.parse(claim.date())), floor, late);
            if (shown != null) {
                kept = true;
                total += shown.movePointRight(2).longValueExact();
            }
            bound.put(claim.id(), shown);
        }
        // As on screen (see Rollup#snapshot): the person's parts of claims shared with them, less the
        // parts of their own claims shared with others, count in their due-total.
        long[] part = Rollup.shareParts(ClaimController.claimsByPerson(c, sheet), PersonController.gradesByPerson(c, sheet),
                rates, PersonController.holdsByPerson(c, sheet), PersonController.retiredOn(c, sheet, today), floor, late)
                .get(personId);
        if (part != null) {
            kept = kept || part[2] > 0;
            total += part[0];
        }
        // As on screen: n/a when the grade in force today has no rate today, unless a counting claim has a figure.
        BigDecimal dueTotal = !kept && rateOn(ratesFor(rates, grades, today), today) == null
                ? null
                : BigDecimal.valueOf(SettingsController.capped(total,
                        SettingsController.cap(c, sheet, latest == null ? today : latest),
                        PoolController.cutTotalsCents(c, sheet).getOrDefault(personId, 0L)), 2);
        return new Taken(bound, count, dueTotal);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement/cancel — cancel the person's last statement
     * (highest seq, then highest id);
     * answers the person. Only a steward may (403); a person with no statement is refused (409). The
     * claims it bound are live again: a figure a statement before it bound is not restored.
     */
    public static void cancel(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may cancel a statement");
            }
            c.setAutoCommit(false);
            try {
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such person");
                        }
                        name = rs.getString(1);
                    }
                }
                long statementId;
                BigDecimal dueTotal;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, due_total FROM statement WHERE sheet_id = ? AND person_id = ? "
                                + "ORDER BY seq DESC, id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("the person has no statement");
                        }
                        statementId = rs.getLong(1);
                        dueTotal = rs.getBigDecimal(2);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE id = ?")) {
                    ps.setLong(1, statementId);
                    ps.executeUpdate();
                }
                // The last statement bound (or unbound) every claim of the person: all are live again.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE sheet_id = ? AND person_id = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                Audit.record("STATEMENT_CANCELLED sheet=" + sheet + " by=" + user + " name=" + name
                        + " due-total=" + (dueTotal == null ? "n/a" : dueTotal.setScale(2).toPlainString()));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(PersonController.person(c, sheet, personId));
        }
    }

    /**
     * Each person's statement summary on the sheet, by person id; a person with none is absent. Their
     * last statement is the one with the highest seq, then the highest id.
     */
    static Map<Long, Summary> summaries(Connection c, String sheet) throws SQLException {
        Map<Long, Summary> out = new HashMap<>();
        Map<Long, List<Line>> lines = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.person_id, COUNT(*) OVER (PARTITION BY s.person_id) cnt, s.due_total, s.statement_date, "
                        + "ROW_NUMBER() OVER (PARTITION BY s.person_id ORDER BY s.seq DESC, s.id DESC) rn "
                        + "FROM statement s WHERE s.sheet_id = ? "
                        + "ORDER BY s.person_id, s.seq, s.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long person = rs.getLong(1);
                    BigDecimal due = rs.getBigDecimal(3);
                    String figure = due == null ? "n/a" : due.setScale(2).toPlainString();
                    String date = rs.getDate(4).toLocalDate().toString();
                    List<Line> own = lines.computeIfAbsent(person, k -> new ArrayList<>());
                    own.add(new Line(date, figure));
                    if (rs.getLong(5) == 1) {
                        out.put(person, new Summary(rs.getLong(2), figure, date, own));
                    }
                }
            }
        }
        return out;
    }

    /**
     * A rate: its percent, from-date (null: the beginning of time) and to-date (null: no end), inclusive,
     * and the level of the sheet it is set on (0: this sheet, 1: its parent, and so on). After is, for a
     * forward-only version, the highest claim added_seq when it was saved (it applies only to claims added
     * later; null: to every claim); older is the version it replaced for its grade and from-date (null: none).
     */
    record Rate(BigDecimal pct, LocalDate from, LocalDate to, int level, Long after, Rate older) {

        /** Whether this version applies to a claim with the added_seq given. */
        boolean appliesTo(long added) {
            return after == null || added > after;
        }
    }

    /**
     * Every rate on the sheet, by grade, then those of its parent sheet, its parent's parent and so on
     * up to {@link SettingsController#PARENT_LEVELS} levels up, each carrying its level. Each is the
     * version in force, carrying its older versions (see {@link Rate#older}).
     */
    static Map<String, List<Rate>> ratesByGrade(Connection c, String sheet) throws SQLException {
        Map<String, List<Rate>> out = new HashMap<>();
        List<String> chain = new ArrayList<>();
        chain.addAll(SettingsController.rateChain(c, sheet));
        for (int level = 0; level < chain.size(); level++) {
            // Older versions by grade and from-date, oldest first, each linked to the one before it.
            Map<String, Rate> older = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, pct, from_date, to_date, after_added FROM rate_version WHERE sheet_id = ? "
                            + "ORDER BY version")) {
                ps.setString(1, chain.get(level));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate from = rs.getObject(3, LocalDate.class);
                        String key = rs.getString(1) + "|" + from;
                        older.put(key, new Rate(rs.getBigDecimal(2), from, rs.getObject(4, LocalDate.class), level,
                                rs.getObject(5, Long.class), older.get(key)));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, pct, from_date, to_date, after_added FROM rate WHERE sheet_id = ?")) {
                ps.setString(1, chain.get(level));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate from = rs.getObject(3, LocalDate.class);
                        out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                                .add(new Rate(rs.getBigDecimal(2), from, rs.getObject(4, LocalDate.class), level,
                                        rs.getObject(5, Long.class), older.get(rs.getString(1) + "|" + from)));
                    }
                }
            }
        }
        return out;
    }

    /**
     * The rates that apply to a claim with the added_seq given: for each grade and from-date, its newest
     * version that applies to it (see {@link Rate#appliesTo}); one with no such version is left out. A
     * forward-only rate saved after the claim was added is so passed over for the rate it replaced.
     */
    static List<Rate> forClaim(List<Rate> rates, long added) {
        List<Rate> out = new ArrayList<>(rates.size());
        for (Rate r : rates) {
            Rate v = r;
            while (v != null && !v.appliesTo(added)) {
                v = v.older();
            }
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }

    /** The rates of the grade a person has in force on a date (none when they have no grade then). */
    static List<Rate> ratesFor(Map<String, List<Rate>> byGrade, List<PersonController.GradeFrom> grades,
            LocalDate date) {
        String grade = PersonController.gradeOn(grades, date);
        return grade == null ? List.of() : byGrade.getOrDefault(grade, List.of());
    }

    /** A claim's due now (see {@link #due}), using the rates of the person's grade in force on its date. */
    static BigDecimal due(ClaimController.Claim claim, Map<String, List<Rate>> byGrade,
            List<PersonController.GradeFrom> grades, SettingsController.Dated floor, Late late) {
        return due(claim, ratesFor(byGrade, grades, LocalDate.parse(claim.date())), floor, late);
    }

    /**
     * The rate percent in force on a date: the latest from-date on or before it (none counts as earliest);
     * none when that rate's to-date is before the date. The sheet's own rates are looked at first; when
     * none of them is in force on the date, its parent's, then its parent's parent's, and so on.
     */
    static BigDecimal rateOn(List<Rate> rates, LocalDate date) {
        int deepest = rates.stream().mapToInt(Rate::level).max().orElse(0);
        for (int level = 0; level <= deepest; level++) {
            BigDecimal pct = rateOn(rates, date, level);
            if (pct != null) {
                return pct;
            }
        }
        return null;
    }

    /** The rate percent in force on a date among the rates set on one level's sheet (see {@link #rateOn}). */
    private static BigDecimal rateOn(List<Rate> rates, LocalDate date, int level) {
        Rate best = null;
        for (Rate r : rates) {
            if (r.level() != level || (r.from() != null && r.from().isAfter(date))) {
                continue;
            }
            if (best == null || (best.from() != null ? r.from() != null && r.from().isAfter(best.from()) : r.from() != null)) {
                best = r;
            }
        }
        return best == null || (best.to() != null && best.to().isBefore(date)) ? null : best.pct();
    }

    /**
     * The figure a claim has now: its settled due, else its bound figure, else its rate figure
     * from the rates that apply to it (see {@link #forClaim}) (no floor: the floor is applied before the late charge, see {@link #due}) (null: n/a). A rate figure rounds by the sheet's policy
     * date (see {@link #rounding}).
     */
    static BigDecimal figure(ClaimController.Claim claim, List<Rate> rates, SettingsController.Dated floor, Late late) {
        if (claim.settledDue() != null) {
            return new BigDecimal(claim.settledDue());
        }
        if (claim.stated()) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        return ClaimController.due(new BigDecimal(claim.amount()),
                rateOn(forClaim(rates, claim.added()), LocalDate.parse(claim.date())),
                rounding(claim, late));
    }

    /**
     * What a claim's live figures are worked out from: the sheet's today, its late
     * percents (each 30-day boundary past a due-by takes the one in force on it) and its policy date (the sheet's today
     * when it has none).
     */
    record Late(LocalDate today, SettingsController.Dated pct, LocalDate policy,
            java.util.NavigableMap<LocalDate, String> modes) {
    }

    /** The sheet's late charge terms and policy date as the connection sees them. */
    static Late late(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        LocalDate policy = SettingsController.policyDate(c, sheet);
        return new Late(today, SettingsController.latePct(c, sheet),
                policy == null ? today : policy, SettingsController.roundingModes(c, sheet));
    }

    /**
     * How a claim's live figures round to the cent: by the sheet's rounding mode in force on its date when
     * it has one; else half up when it is dated before the policy date,
     * half to even when on or after it. A correction goes by the date of the claim it corrects.
     */
    static java.math.RoundingMode rounding(ClaimController.Claim claim, Late late) {
        java.util.Map.Entry<LocalDate, String> mode = late.modes().floorEntry(claim.roundingDate());
        if (mode != null && !mode.getValue().isEmpty()) {
            return mode.getValue().equals(SettingsController.HALF_UP) ? java.math.RoundingMode.HALF_UP
                    : java.math.RoundingMode.HALF_EVEN;
        }
        return claim.roundingDate().isBefore(late.policy())
                ? java.math.RoundingMode.HALF_UP
                : java.math.RoundingMode.HALF_EVEN;
    }

    /**
     * Whether a claim is overdue: it is OPEN or PENDING, not deferred, and its due-by (fixed when it was
     * created) plus its grace days (see {@link ClaimController.Claim#grace}) is before today.
     */
    static boolean overdue(ClaimController.Claim claim, Late late) {
        return (claim.status().equals("OPEN") || claim.status().equals("PENDING")) && !claim.deferred()
                && claim.lateFrom().isBefore(late.today());
    }

    /**
     * A claim's late charge on a figure: for each full 30 days the claim is overdue, the late percent
     * in force on that boundary date (its due-by plus 30, 60, 90 ... days) of the figure plus the
     * charges of the boundaries before it (it compounds), each rounded to the cent by the policy date
     * (see {@link #rounding}), added up; a boundary whose percent is 0.00 adds nothing. Zero when it is waived, not overdue, has no figure or is a correction.
     */
    static BigDecimal lateCharge(ClaimController.Claim claim, BigDecimal figure, Late late) {
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        if (figure == null || claim.correction() || claim.waived() || !overdue(claim, late)) {
            return total;
        }
        LocalDate dueBy = claim.lateFrom(); // the 30-day boundaries count from the due-by plus the grace
        long periods = java.time.temporal.ChronoUnit.DAYS.between(dueBy, late.today()) / 30;
        java.math.RoundingMode mode = rounding(claim, late);
        for (long k = 1; k <= periods; k++) {
            BigDecimal pct = late.pct().on(dueBy.plusDays(30 * k));
            total = total.add(figure.add(total).multiply(pct).divide(BigDecimal.valueOf(100), 2, mode));
        }
        return total;
    }

    /**
     * A claim's due now: a settled claim's frozen figure; a bound claim's bound figure (its due as shown
     * when the statement was taken, floor and late charge included: it no longer follows the sheet's
     * today); else its floored figure — the greater of the sheet's floor in force on its date and its
     * figure (see {@link #figure}) — with the late charge worked out on that floored figure on top.
     * A correction has no floor and no charge. Null: n/a.
     */
    static BigDecimal due(ClaimController.Claim claim, List<Rate> rates, SettingsController.Dated floor, Late late) {
        return due(claim, figure(claim, rates, floor, late), floor, late);
    }

    /** A claim's due on the figure given (see {@link #due(ClaimController.Claim, List, SettingsController.Dated, Late)}). */
    static BigDecimal due(ClaimController.Claim claim, BigDecimal figure, SettingsController.Dated floor, Late late) {
        if (figure == null || claim.settledDue() != null || claim.stated()) {
            return figure;
        }
        if (claim.correction()) {
            return figure.add(lateCharge(claim, figure, late));
        }
        BigDecimal least = floor.on(LocalDate.parse(claim.date())).setScale(2);
        BigDecimal floored = figure.compareTo(least) >= 0 ? figure : least;
        return floored.add(lateCharge(claim, floored, late));
    }
}
