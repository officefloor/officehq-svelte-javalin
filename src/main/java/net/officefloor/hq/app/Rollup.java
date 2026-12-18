package net.officefloor.hq.app;

import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The sheet's rollup: each person's claimed and due-total, and the sheet's claimed-total and
 * due-total, figured exactly as the screen shows them.
 *
 * <ul>
 * <li>A person's claimed is the sum of the amounts of their counting (OPEN, PENDING or SETTLED) claims,
 * leaving out corrections (claims that correct another);
 * a PENDING claim counts as open everywhere, and is bound by a statement like any other.</li>
 * <li>A person's due-total is the sum of their counting claims' figures (a settled claim's frozen
 * due, otherwise the figure their last statement bound it to, otherwise its amount at the rate of
 * the grade the person had on the claim's date in force on that date; none counts as 0.00),
 * an overdue OPEN claim's with its late charge on top ({@link ClaimController.Late}), and an unsettled one at least
 * the sheet's floor in force on the claim's date, applied first, the late charge worked on the floored figure (a correction has neither). It is n/a when the grade
 * the person has on the sheet's today has no rate in force then and no counting claim has a figure
 * (frozen, bound, or live at the rate of an earlier grade).</li>
 * <li>A due-total (not n/a) above the sheet's cap (in force on its today) is the cap.</li>
 * <li>The sheet's totals are the sums over everyone (n/a counting as 0.00).</li>
 * <li>A hold (on a person, or on a claim of its own) takes nothing out of any of these figures; it only
 * leaves the held person out of the pool cuts. All of a person's open claims once their retirement date is reached (the sheet's today on or after
 * it) count in none of these, claimed included, unless bound by a statement.</li>
 * </ul>
 *
 * <p>A change takes a {@link #before} snapshot first (which locks the sheet, so changes to one sheet
 * happen one at a time), makes its change, and then appends {@link #lines} to its own audit record:
 * a ROLLUP line per person whose figures moved (or who is new), in the order they were added, then a
 * TOTALS line when the sheet's totals moved, then an ALERT line per person (in the same order) whose due-total went
 * from at or below the sheet's alert threshold (or none) to above it. A person's overdue-total is the sum of the figures of their
 * counting open (OPEN or PENDING) claims whose due-by is before the sheet's today (uncapped), and the
 * sheet's overdue-total the sum over everyone. Both sheet totals (due and overdue) leave out the single
 * highest and single lowest person's figure when three or more people have one (n/a is no figure); a change that moves one is followed by the lines too.
 */
public final class Rollup {

    private Rollup() {
    }

    record Figures(String name, String claimed, String dueTotal, String overdueTotal, int score, String settledTotal, String openTotal) { // score: as the screen shows it
    }

    record Snapshot(Map<Long, Figures> people, String claimedTotal, String dueTotal, String overdueTotal,
            int overdueCount) { // overdueCount: the sheet's overdue claims that count, as the screen counts them
    }

    /** Lock the sheet for this change and take its rollup as it stands before the change. */
    static Snapshot before(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
            }
        }
        return snapshot(c, sheet);
    }

    /** The ROLLUP and TOTALS lines for what moved between {@code before} and the sheet now. */
    static List<String> lines(Connection c, String sheet, String user, Snapshot before) throws SQLException {
        Snapshot after = snapshot(c, sheet);
        List<String> lines = new ArrayList<>();
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was == null || !was.claimed().equals(now.claimed()) || !was.dueTotal().equals(now.dueTotal())
                    || !was.overdueTotal().equals(now.overdueTotal())) {
                lines.add(Audit.change("ROLLUP", sheet, user,
                        "person=" + now.name(), "claimed=" + now.claimed(), "due-total=" + now.dueTotal(),
                        "overdue-total=" + now.overdueTotal()));
            }
        }
        if (!Objects.equals(before.claimedTotal(), after.claimedTotal())
                || !Objects.equals(before.dueTotal(), after.dueTotal())
                || !Objects.equals(before.overdueTotal(), after.overdueTotal())) {
            lines.add(Audit.change("TOTALS", sheet, user,
                    "claimed-total=" + after.claimedTotal(), "due-total=" + after.dueTotal(),
                    "overdue-total=" + after.overdueTotal()));
        }
        BigDecimal threshold = SettingsController.alertThreshold(c, sheet);
        if (threshold != null) {
            for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
                Figures now = e.getValue();
                Figures was = before.people().get(e.getKey());
                if (above(now.dueTotal(), threshold) && (was == null || !above(was.dueTotal(), threshold))) {
                    lines.add(Audit.change("ALERT", sheet, user, "name=" + now.name(), "due-total=" + now.dueTotal()));
                }
            }
        }
        return lines;
    }

    /** Whether a due-total (n/a is none) is above the threshold. */
    private static boolean above(String dueTotal, BigDecimal threshold) {
        try {
            return new BigDecimal(dueTotal).compareTo(threshold) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** The sheet's rollup as it stands now, within a change that already took {@link #before}. */
    static Snapshot now(Connection c, String sheet) throws SQLException {
        return snapshot(c, sheet);
    }

    /** The change's own line followed by its rollup lines. */
    static List<String> withLines(String entry, Connection c, String sheet, String user, Snapshot before)
            throws SQLException {
        return withLines(List.of(entry), c, sheet, user, before);
    }

    /** {@link #withLines(String, Connection, String, String, Snapshot)} with several entry lines. */
    static List<String> withLines(List<String> entries, Connection c, String sheet, String user, Snapshot before)
            throws SQLException {
        List<String> all = new ArrayList<>(entries);
        all.addAll(lines(c, sheet, user, before));
        return all;
    }

    /**
     * A grade's rate: {@code level} is 0 for the sheet's own, 1 for its parent's, 2 for the parent's
     * parent and 3 for the one above that. A list may hold several versions of the rate for one from-date:
     * {@code order} tells them apart (the higher the newer). {@code after} is a forward-only version's
     * number (see V86): it applies only to claims added with a greater number; null applies to every claim.
     */
    record Rate(LocalDate from, LocalDate to, BigDecimal pct, int level, Long after, long order) { // from: null applies from the start; to: null has no end

        Rate(LocalDate from, LocalDate to, BigDecimal pct, int level) {
            this(from, to, pct, level, null, 0);
        }

        Rate(LocalDate from, LocalDate to, BigDecimal pct) {
            this(from, to, pct, 0);
        }

        /** Whether this version applies to a claim added with the number (null: without regard to forward-only). */
        boolean appliesTo(Long added) {
            return added == null || after == null || after < added;
        }
    }

    private static LocalDate key(Rate r) {
        return r.from() == null ? LocalDate.MIN : r.from();
    }

    /**
     * The rate in force on the date: the sheet's own, else (when it has none in force) its parent's,
     * then the parent's parent, up to {@link Rates#LEVELS} levels up, then the sheets it was cloned from
     * ({@link Rates#chain}); null when none is. This is the
     * rate as the rates panel shows it, without regard to forward-only rates.
     */
    static BigDecimal rateOn(List<Rate> rates, LocalDate date) {
        return rateFor(rates, date, null);
    }

    /**
     * {@link #rateOn} for a claim added with the number {@code added}: leaving out the forward-only
     * versions saved after it was added (null: none left out).
     */
    static BigDecimal rateFor(List<Rate> rates, LocalDate date, Long added) {
        int top = 0;
        for (Rate r : rates) {
            top = Math.max(top, r.level());
        }
        for (int level = 0; level <= top; level++) {
            BigDecimal pct = rateOn(rates, date, level, added);
            if (pct != null) {
                return pct;
            }
        }
        return null;
    }

    private static BigDecimal rateOn(List<Rate> rates, LocalDate date, int level, Long added) {
        Rate best = null;
        for (Rate r : rates) {
            if (r.level() != level || (r.from() != null && r.from().isAfter(date)) || !r.appliesTo(added)) {
                continue;
            }
            if (best == null || key(r).isAfter(key(best)) || (key(r).equals(key(best)) && r.order() > best.order())) {
                best = r;
            }
        }
        if (best == null || (best.to() != null && best.to().isBefore(date))) {
            return null; // none in force, or the one that would apply has ended
        }
        return best.pct();
    }

    /**
     * Each person's due-total for a period: their claims due by from {@code from} to {@code to} (inclusive)
     * that counted at the end of {@code to}, by person id, for every person on the sheet (0.00 with none),
     * in the order they were added. A claim counts by the status its log records it had at the end of
     * {@code to} (the last entry on or before it; none when it was added after): SETTLED, or open (OPEN
     * or PENDING) and either bound by a statement or dated within none of its person's holds. Its figure
     * is its due as shown now, and a claim deferred now is left out, as in the live totals.
     */
    static Map<Long, BigDecimal> dueBetweenByPerson(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        return figuresByPerson(c, sheet, to, " AND c.due_by >= ? AND c.due_by <= ?", from, to);
    }

    /**
     * Each person's carried figure for the period from {@code from} to {@code to}, by person id (every
     * person on the sheet, 0.00 for none): the figures (their dues as shown now) of their claims that
     * counted at the end of {@code to}, belong to a period ending before {@code from} and were OPEN or
     * PENDING at the end of {@code to}, by the status log.
     */
    static Map<Long, BigDecimal> carriedByPerson(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        return figuresByPerson(c, sheet, to, " AND " + statusAtEnd("c") + " IN ('OPEN', 'PENDING')"
                + " AND EXISTS (SELECT 1 FROM period q WHERE q.sheet_id = c.sheet_id AND q.from_date <= c.due_by"
                + " AND q.to_date >= c.due_by AND q.to_date < ?)", to, from);
    }

    /**
     * Each person's open figure at the end of {@code end}, by person id (every person on the sheet, 0.00
     * for none): the figures of their claims that counted at the end of {@code end}, belong to a period
     * starting from {@code from} to {@code to} (inclusive) and were OPEN or PENDING at the end of {@code end}.
     */
    static Map<Long, BigDecimal> openAtEndByPerson(Connection c, String sheet, LocalDate from, LocalDate to,
            LocalDate end) throws SQLException {
        return figuresByPerson(c, sheet, end, " AND " + statusAtEnd("c") + " IN ('OPEN', 'PENDING')"
                + " AND EXISTS (SELECT 1 FROM period q WHERE q.sheet_id = c.sheet_id AND q.from_date <= c.due_by"
                + " AND q.to_date >= c.due_by AND q.from_date >= ? AND q.from_date <= ?)", end, from, to);
    }

    /**
     * Each person's figures (every person on the sheet, 0.00 for none) of their claims that counted at the
     * end of {@code to} and match {@code extra} (an SQL condition on claim {@code c}, bound to {@code params}).
     */
    private static Map<Long, BigDecimal> figuresByPerson(Connection c, String sheet, LocalDate to, String extra,
            LocalDate... params) throws SQLException {
        Map<Long, BigDecimal> byPerson = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY list_position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byPerson.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                }
            }
        }
        Map<String, List<Rate>> rates = rates(c, sheet);
        Map<Long, List<PersonController.DatedGrade>> grades = PersonController.grades(c, sheet);
        SettingsController.Dated floor = SettingsController.floors(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        ClaimController.Rounding rounding = ClaimController.Rounding.of(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.settled_due, c.stated, c.stated_due, c.status, "
                        + ClaimController.ROUND_ON + ", c.due_by, c.stated_na, c.added_seq, c.waived FROM claim c "
                        + "WHERE c.sheet_id = ? AND " + countedAtEnd("c") + extra)) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(to));
            ps.setDate(3, java.sql.Date.valueOf(to));
            int i = 4;
            for (LocalDate d : params) {
                ps.setDate(i++, java.sql.Date.valueOf(d));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate date = rs.getDate(3).toLocalDate();
                    String grade = PersonController.gradeOn(grades.getOrDefault(rs.getLong(1), List.of()), date);
                    BigDecimal figure = figure(rs.getBigDecimal(2), date, rs.getBigDecimal(4),
                            rs.getBoolean(5) ? rs.getBigDecimal(6) : null, rs.getBoolean(5) && rs.getBoolean(10),
                            grade, rates.getOrDefault(grade, List.of()), floor,
                            rs.getString(7), rs.getDate(9).toLocalDate(), late,
                            rounding.mode(rs.getDate(8).toLocalDate()), rs.getLong(11), rs.getBoolean(12));
                    if (figure != null && byPerson.containsKey(rs.getLong(1))) {
                        byPerson.merge(rs.getLong(1), figure, BigDecimal::add);
                    }
                }
            }
        }
        return byPerson;
    }

    /** SQL: the status the claim {@code claim} (its alias) had at the end of a date (one parameter); null before it was added. */
    private static String statusAtEnd(String claim) {
        return "(SELECT l.status FROM claim_log l WHERE l.claim_id = " + claim + ".id AND l.on_date <= ? "
                + "ORDER BY l.id DESC FETCH FIRST 1 ROW ONLY)";
    }

    /**
     * SQL true when the claim {@code claim} (its alias) counted at the end of a date (two parameters, each
     * that date): see {@link #dueBetweenByPerson}.
     */
    // A retirement leaves out only a claim that is still open now; a hold leaves out none.
    private static String countedAtEnd(String claim) {
        String at = statusAtEnd(claim);
        return "((" + at + " = 'SETTLED' OR (" + at + " IN ('OPEN', 'PENDING') AND (" + claim + ".stated OR " + claim + ".status NOT IN ('OPEN', 'PENDING') OR (NOT " + PersonController.retiredReached(claim) + "))))"
                + " AND NOT " + PersonController.deferred(claim) + ")";
    }

    /**
     * One claim's due as the screen shows it now (whatever its status, and whether or not its person is
     * held), worked out as for a counting claim's figure; "n/a" for none.
     */
    static String claimDue(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.settled_due, c.stated, c.stated_due, c.status, "
                        + ClaimController.ROUND_ON + ", c.due_by, c.stated_na, c.added_seq, c.waived FROM claim c WHERE c.id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim on this sheet");
                }
                LocalDate date = rs.getDate(3).toLocalDate();
                String grade = PersonController.gradeOn(
                        PersonController.grades(c, sheet).getOrDefault(rs.getLong(1), List.of()), date);
                BigDecimal figure = figure(rs.getBigDecimal(2), date, rs.getBigDecimal(4),
                        rs.getBoolean(5) ? rs.getBigDecimal(6) : null, rs.getBoolean(5) && rs.getBoolean(10),
                        grade, rates(c, sheet).getOrDefault(grade, List.of()),
                        SettingsController.floors(c, sheet), rs.getString(7), rs.getDate(9).toLocalDate(),
                        ClaimController.Late.of(c, sheet),
                        ClaimController.Rounding.of(c, sheet).mode(rs.getDate(8).toLocalDate()), rs.getLong(11), rs.getBoolean(12));
                return figure == null ? "n/a" : ClaimController.money(figure);
            }
        }
    }

    record Preview(int count, String diff) {
    }

    /**
     * What a candidate rate for a grade would do: over the OPEN and PENDING claims whose person has
     * that grade on the claim's date, how many would show a different due were the candidate the
     * grade's rate on every date, and the sum of new due minus current due (n/a counting as 0.00).
     * A claim bound by a statement keeps its bound figure, so it does not change.
     */
    static Preview preview(Connection c, String sheet, String grade, BigDecimal pct) throws SQLException {
        Map<String, List<Rate>> rates = rates(c, sheet);
        List<Rate> candidate = List.of(new Rate(null, null, pct));
        SettingsController.Dated floor = SettingsController.floors(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        ClaimController.Rounding rounding = ClaimController.Rounding.of(c, sheet);
        Map<Long, List<PersonController.DatedGrade>> grades = PersonController.grades(c, sheet);
        int count = 0;
        BigDecimal diff = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.settled_due, c.stated, c.stated_due, c.status, "
                        + ClaimController.ROUND_ON + ", c.due_by, c.stated_na, c.added_seq, c.waived FROM claim c "
                        + "WHERE c.sheet_id = ? AND c.status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate date = rs.getDate(3).toLocalDate();
                    if (!grade.equals(PersonController.gradeOn(grades.getOrDefault(rs.getLong(1), List.of()), date))) {
                        continue;
                    }
                    BigDecimal amount = rs.getBigDecimal(2);
                    BigDecimal settled = rs.getBigDecimal(4);
                    BigDecimal bound = rs.getBoolean(5) ? rs.getBigDecimal(6) : null;
                    boolean boundNa = rs.getBoolean(5) && rs.getBoolean(10);
                    String status = rs.getString(7);
                    LocalDate dueBy = rs.getDate(9).toLocalDate();
                    java.math.RoundingMode mode = rounding.mode(rs.getDate(8).toLocalDate());
                    BigDecimal now = figure(amount, date, settled, bound, boundNa, grade,
                            rates.getOrDefault(grade, List.of()), floor, status, dueBy, late, mode, rs.getLong(11), rs.getBoolean(12));
                    BigDecimal then = figure(amount, date, settled, bound, boundNa, grade,
                            candidate, floor, status, dueBy, late, mode, null, rs.getBoolean(12));
                    BigDecimal a = now == null ? BigDecimal.ZERO : now;
                    BigDecimal b = then == null ? BigDecimal.ZERO : then;
                    if (now == null ? then != null : then == null || now.compareTo(then) != 0) {
                        count++;
                        diff = diff.add(b.subtract(a));
                    }
                }
            }
        }
        return new Preview(count, ClaimController.money(diff));
    }

    /**
     * A counting claim's figure: its frozen due, else its bound figure (as shown when bound, charge and
     * floor included), else its rate figure, at least the floor, with the late charge of an overdue OPEN claim worked on that floored figure on top; null for none (also when a statement bound it to n/a).
     */
    private static BigDecimal figure(BigDecimal amount, LocalDate date, BigDecimal settled, BigDecimal bound, boolean boundNa,
            String grade, List<Rate> gradeRates, SettingsController.Dated floor, String status, LocalDate dueBy, ClaimController.Late late, java.math.RoundingMode mode,
            Long added, boolean waived) {
        if (settled != null) {
            return settled;
        }
        if (boundNa) {
            return null; // bound to n/a (its rate had ended): no figure, nor a late charge to add to
        }
        if (bound != null) {
            return bound; // a statement binds the figure as shown, late charge and floor included
        }
        BigDecimal base = ClaimController.due(amount, rateFor(gradeRates, date, added), mode);
        return late.live(status, waived, grade, date, dueBy, amount, base, floor.moneyOn(date), mode);
    }

    /** Every grade's rates: the sheet's own and those of its ancestors, each with its level. */
    private static Map<String, List<Rate>> rates(Connection c, String sheet) throws SQLException {
        return Rates.layered(c, sheet);
    }

    private static Snapshot snapshot(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<String, List<Rate>> rates = rates(c, sheet);
        SettingsController.Dated floor = SettingsController.floors(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        ClaimController.Rounding rounding = ClaimController.Rounding.of(c, sheet);
        // A person's cap is the one in force on the date of their latest claim that counts (today with none).
        SettingsController.Dated caps = SettingsController.caps(c, sheet);
        Map<Long, Long> cuts = caps.values().isEmpty() && caps.start() == null ? Map.of() : Cuts.totals(c, sheet, today);
        final class Acc {
            String name;
            List<PersonController.DatedGrade> grades;
            BigDecimal claimed = BigDecimal.ZERO.setScale(2);
            BigDecimal due = BigDecimal.ZERO.setScale(2);
            BigDecimal overdue = BigDecimal.ZERO.setScale(2); // figures of its overdue open claims
            boolean kept; // a counting claim has a figure
            BigDecimal settled = BigDecimal.ZERO.setScale(2); // figures of its SETTLED claims that correct nothing
            int overdueCount; // how many of its claims are overdue
            BigDecimal settledAll = BigDecimal.ZERO.setScale(2); // figures of its SETTLED claims, corrections included
            BigDecimal open = BigDecimal.ZERO.setScale(2); // figures of its OPEN and PENDING claims
            LocalDate latest; // the date of its latest claim that counts (null with none)

            void counted(LocalDate date) {
                if (latest == null || date.isAfter(latest)) {
                    latest = date;
                }
            }
        }
        Map<Long, Acc> people = new LinkedHashMap<>();
        Map<Long, List<PersonController.DatedGrade>> grades = PersonController.grades(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY list_position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Acc a = new Acc();
                    a.name = rs.getString(2);
                    a.grades = grades.getOrDefault(rs.getLong(1), List.of());
                    people.put(rs.getLong(1), a);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.settled_due, c.stated, c.stated_due, c.status, "
                        + ClaimController.ROUND_ON + ", c.due_by, c.stated_na, c.corrects, c.added_seq, c.waived, "
                        + "CASE WHEN " + PersonController.countsLive("c") + " THEN TRUE ELSE FALSE END, c.id FROM claim c "
                        + "WHERE c.sheet_id = ? AND " + PersonController.countsClaimed("c"))) {
            ps.setString(1, sheet);
            Map<Long, List<ClaimController.Share>> shares = ClaimController.shares(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Acc a = people.get(rs.getLong(1));
                    if (a == null) {
                        continue;
                    }
                    BigDecimal amount = rs.getBigDecimal(2);
                    BigDecimal settled = rs.getBigDecimal(4);
                    BigDecimal bound = rs.getBoolean(5) ? rs.getBigDecimal(6) : null;
                    if (rs.getString(11) == null) { // a correction is left out of claimed
                        a.claimed = a.claimed.add(amount);
                    }
                    if (!rs.getBoolean(14)) { // held: in claimed, but its due leaves the totals
                        continue;
                    }
                    LocalDate date = rs.getDate(3).toLocalDate();
                    a.counted(date);
                    for (ClaimController.Share sh : shares.getOrDefault(rs.getLong(15), List.of())) {
                        Acc h = people.get(sh.personId());
                        if (h != null) {
                            h.counted(date);
                        }
                    }
                    String status = rs.getString(7);
                    LocalDate dueBy = rs.getDate(9).toLocalDate();
                    String grade = PersonController.gradeOn(a.grades, date);
                    BigDecimal figure = figure(amount, date, settled, bound, rs.getBoolean(5) && rs.getBoolean(10),
                            grade, rates.getOrDefault(grade, List.of()), floor, status, dueBy, late,
                            rounding.mode(rs.getDate(8).toLocalDate()), rs.getLong(12), rs.getBoolean(13));
                    if (figure != null) {
                        a.kept = true;
                        // A shared claim's holders each count their part (at their own grade's rate on the claim's
                        // date; a settled claim's frozen due split by share); its own person counts the rest.
                        BigDecimal own = figure;
                        for (ClaimController.Share sh : shares.getOrDefault(rs.getLong(15), List.of())) {
                            Acc h = people.get(sh.personId());
                            if (h == null) {
                                continue;
                            }
                            BigDecimal part;
                            if (settled != null) { // a settled claim keeps its parts as frozen
                                part = ClaimController.part(figure, new BigDecimal(sh.share()));
                            } else {
                                String holderGrade = PersonController.gradeOn(h.grades, date);
                                part = ClaimController.holderPart(amount, new BigDecimal(sh.share()),
                                        holderGrade == null ? null
                                                : rateFor(rates.getOrDefault(holderGrade, List.of()), date, rs.getLong(12)),
                                        rounding.mode(rs.getDate(8).toLocalDate()));
                            }
                            if (part == null) { // the holder's grade has no rate: their part is 0.00
                                continue;
                            }
                            own = own.subtract(part);
                            h.kept = true;
                            h.due = h.due.add(part);
                            if ("SETTLED".equals(status)) {
                                h.settledAll = h.settledAll.add(part);
                            } else {
                                h.open = h.open.add(part);
                            }
                            if ("SETTLED".equals(status) && rs.getString(11) == null) {
                                h.settled = h.settled.add(part);
                            }
                        }
                        a.due = a.due.add(own);
                        if ("SETTLED".equals(status)) {
                            a.settledAll = a.settledAll.add(own);
                        } else {
                            a.open = a.open.add(own);
                        }
                        if ("SETTLED".equals(status) && rs.getString(11) == null) { // a correction is left out of the score
                            a.settled = a.settled.add(own);
                        }
                        // Overdue: open (OPEN or PENDING) and its due-by plus its grade's grace before the sheet's today, as the screen shows.
                        if (late.overdue(status, grade, date, dueBy)) {
                            a.overdue = a.overdue.add(figure);
                        }
                    }
                    // An overdue claim that counts is counted, as the screen counts it, with a figure or none (n/a).
                    if (late.overdue(status, grade, date, dueBy)) {
                        a.overdueCount++;
                    }
                }
            }
        }
        Map<Long, Figures> figures = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO.setScale(2);
        List<BigDecimal> dues = new ArrayList<>();
        List<BigDecimal> overdues = new ArrayList<>();
        int overdueCount = 0;
        for (Map.Entry<Long, Acc> e : people.entrySet()) {
            Acc a = e.getValue();
            overdueCount += a.overdueCount;
            boolean hasRate = rateOn(rates.getOrDefault(PersonController.gradeOn(a.grades, today), List.of()), today) != null;
            boolean shown = hasRate || a.kept;
            BigDecimal cap = caps.moneyOn(a.latest == null ? today : a.latest);
            BigDecimal due = SettingsController.capped(a.due, cap, cuts.getOrDefault(e.getKey(), 0L));
            figures.put(e.getKey(), new Figures(a.name, ClaimController.money(a.claimed),
                    shown ? ClaimController.money(due) : "n/a", ClaimController.money(a.overdue), score(a.settled, a.overdueCount),
                    ClaimController.money(a.settledAll), ClaimController.money(a.open)));
            overdues.add(a.overdue);
            claimedTotal = claimedTotal.add(a.claimed);
            if (shown) {
                dues.add(due);
            }
        }
        return new Snapshot(figures, ClaimController.money(claimedTotal), ClaimController.money(trimmedSum(dues)),
                ClaimController.money(trimmedSum(overdues)), overdueCount);
    }

    /**
     * A person's score: their settled figures (corrections left out) divided by 100, minus 5 for every overdue claim, rounded
     * half to even to a whole number.
     */
    static int score(BigDecimal settled, int overdueCount) {
        return settled.subtract(BigDecimal.valueOf(500L * overdueCount))
                .divide(BigDecimal.valueOf(100), 0, java.math.RoundingMode.HALF_EVEN).intValueExact();
    }

    /**
     * A sheet total over the people's figures: their sum, leaving out the single highest and the single
     * lowest figure when there are three or more.
     */
    static BigDecimal trimmedSum(List<BigDecimal> figures) {
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        for (BigDecimal f : figures) {
            sum = sum.add(f);
        }
        if (figures.size() >= 3) {
            sum = sum.subtract(java.util.Collections.max(figures)).subtract(java.util.Collections.min(figures));
        }
        return sum;
    }
}
