package net.officefloor.hq.app;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The sheet's figures as the screen shows them — each person's claimed, due-total and overdue-total,
 * and the sheet's claimed-total, due-total and overdue-total (the sheet's due- and overdue-totals
 * leave out the highest and lowest person's figure when three or more have one) — worked out on the server, so a change can audit the figures it moved.
 *
 * <p>A change takes a {@link #before} snapshot first (which locks the sheet's row, so changes to a
 * sheet are rolled up one at a time), makes its change and writes its own audit lines, then calls
 * {@link Snapshot#audit}: one {@code ROLLUP} line per person whose figures moved (people in the order
 * they were added; a new person counts as moved), then a {@code TOTALS} line when the sheet's totals
 * moved, then, while the sheet has an alert threshold, an {@code ALERT} line per person (in list order)
 * whose due-total went from at or below it (or none) to above it.
 */
public final class Rollup {

    private static final String NA = "n/a";

    /**
     * The claims (alias {@code cl}, joined to their person {@code p}) that count in the live totals:
     * SETTLED ones, and OPEN or PENDING ones unless their
     * person's retirement date is reached (a hold takes a claim out of no total) (the sheet's today on or after it), and not bound by a statement (a stated claim); a claim deferred past the sheet's
     * today counts in none.
     */
    static final String COUNTED_CL = countedWith("cl.status");

    /**
     * The claims (alias {@code cl}, joined to their person {@code p}) whose amount counts in claimed
     * and the claimed-total: as {@link #COUNTED_CL}.
     */
    static final String CLAIMED_CL = "((cl.status = 'SETTLED' OR (cl.status IN ('OPEN', 'PENDING') AND ("
            + "cl.stated OR NOT " + PersonController.RETIRED_NOW_P + "))) AND NOT "
            + ClaimController.DEFERRED_CL + ")";

    /** {@link #COUNTED_CL} with the claim's status taken from the SQL expression {@code status}. */
    private static String countedWith(String status) {
        return "((" + status + " = 'SETTLED' OR (" + status + " IN ('OPEN', 'PENDING') AND ("
                + "cl.stated OR NOT " + PersonController.RETIRED_NOW_P
                // A retirement leaves out only a claim still live now: one settled or voided since counts
                // by the status it had then.
                + " OR cl.status NOT IN ('OPEN', 'PENDING')))) AND NOT "
                + ClaimController.DEFERRED_CL + ")";
    }

    /**
     * The claim's (alias {@code cl}) status at the end of {@code date}, as its status log records it:
     * its last log line dated on or before it; null when it was added after; as it is now when it has
     * no log at all.
     */
    private static String statusAsOf(LocalDate date) {
        String day = "DATE '" + date + "'";
        return "(CASE WHEN EXISTS (SELECT 1 FROM claim_log l0 WHERE l0.claim_id = cl.id)"
                + " THEN (SELECT l.status FROM claim_log l WHERE l.claim_id = cl.id AND l.log_date <= " + day
                + " ORDER BY l.id DESC LIMIT 1) ELSE cl.status END)";
    }

    private Rollup() {
    }

    /** A person's figures: claimed and due-total ("n/a" when it has none; at most the sheet's cap), two decimals. */
    record Figures(String name, String claimed, String dueTotal, String overdueTotal, String score, String settledTotal,
            String openTotal, String cutTotal) {
    }

    /**
     * A person's score: their settled figures (the figures of their SETTLED claims that count and correct nothing) divided
     * by 100, minus 5 for every overdue claim of theirs that counts, rounded half to even to a whole number.
     */
    private static String score(BigDecimal settled, int overdueCount) {
        BigDecimal s = settled.movePointLeft(2).subtract(BigDecimal.valueOf(5L * overdueCount))
                .setScale(0, java.math.RoundingMode.HALF_EVEN);
        return s.signum() == 0 ? "0" : s.toPlainString();
    }

    /** The sheet's figures at one moment. */
    public record Snapshot(String sheet, Map<Long, Figures> people, String claimedTotal, String dueTotal,
            String overdueTotal, int overdueCount) {

        /**
         * Audits each person's due-total as this snapshot holds it, one SNAPSHOT line per person in list
         * order, and keeps each as one of the person's snapshot lines for {@code day}, the day being left.
         */
        public void auditSnapshot(Connection c, String by, LocalDate day) throws SQLException {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_snapshot (sheet_id, person_id, snap_day, due_total) VALUES (?, ?, ?, ?)")) {
                for (Map.Entry<Long, Figures> e : people.entrySet()) {
                    Figures f = e.getValue();
                    ps.setString(1, sheet);
                    ps.setLong(2, e.getKey());
                    ps.setDate(3, Date.valueOf(day));
                    ps.setString(4, f.dueTotal());
                    ps.executeUpdate();
                    Audit.change("SNAPSHOT", sheet, by, "name=" + f.name(), "due-total=" + f.dueTotal());
                }
            }
        }

        /** Audits each person's score as this snapshot holds it, one SCORE line per person in list order. */
        public void auditScores(String by) {
            for (Figures f : people.values()) {
                Audit.change("SCORE", sheet, by, "name=" + f.name(), "score=" + f.score());
            }
        }

        /** Audits every person's figures (a ROLLUP line each, in list order) and the sheet's totals. */
        public void auditAll(String by) {
            for (Figures f : people.values()) {
                Audit.change("ROLLUP", sheet, by, "person=" + f.name(), "claimed=" + f.claimed(),
                        "due-total=" + f.dueTotal(), "overdue-total=" + f.overdueTotal());
            }
            Audit.change("TOTALS", sheet, by, "claimed-total=" + claimedTotal, "due-total=" + dueTotal,
                    "overdue-total=" + overdueTotal);
        }

        /** Audits the figures that moved between this snapshot and the sheet as it is now. */
        public void audit(Connection c, String by) throws SQLException {
            Snapshot after = take(c, sheet);
            for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
                Figures was = people.get(e.getKey());
                Figures now = e.getValue();
                if (was == null || !was.claimed().equals(now.claimed()) || !was.dueTotal().equals(now.dueTotal())
                        || !was.overdueTotal().equals(now.overdueTotal())) {
                    Audit.change("ROLLUP", sheet, by, "person=" + now.name(), "claimed=" + now.claimed(),
                            "due-total=" + now.dueTotal(), "overdue-total=" + now.overdueTotal());
                }
            }
            if (!claimedTotal.equals(after.claimedTotal()) || !dueTotal.equals(after.dueTotal())
                    || !overdueTotal.equals(after.overdueTotal())) {
                Audit.change("TOTALS", sheet, by, "claimed-total=" + after.claimedTotal(),
                        "due-total=" + after.dueTotal(), "overdue-total=" + after.overdueTotal());
            }
            BigDecimal threshold = SettingController.alertThreshold(c, sheet);
            if (threshold != null) {
                for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
                    Figures was = people.get(e.getKey());
                    Figures now = e.getValue();
                    if (above(now, threshold) && (was == null || !above(was, threshold))) {
                        Audit.change("ALERT", sheet, by, "name=" + now.name(), "due-total=" + now.dueTotal());
                    }
                }
            }
        }
    }

    /** Whether a person's due-total is above the alert threshold (no due-total never is). */
    private static boolean above(Figures f, BigDecimal threshold) {
        return !NA.equals(f.dueTotal()) && new BigDecimal(f.dueTotal()).compareTo(threshold) > 0;
    }

    /** Locks the sheet's row (404 when there is none) and snapshots its figures before a change. */
    public static Snapshot before(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
        }
        return take(c, sheet);
    }

    private record Counted(long personId, String status, BigDecimal amount, LocalDate date, BigDecimal settledDue, boolean stated,
            BigDecimal statedDue, String corrects, LocalDate dueBy, long id, boolean dueCounts) {
    }

    /** The columns {@link #counted} reads, in order. */
    private static final String COUNTED_COLUMNS =
            "cl.person_id, cl.status, cl.amount, cl.claim_date, cl.settled_due, cl.stated, cl.stated_due, cl.corrects, cl.due_by, cl.id";

    private static Counted counted(ResultSet rs) throws SQLException {
        return new Counted(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3), rs.getDate(4).toLocalDate(),
                rs.getBigDecimal(5), rs.getBoolean(6), rs.getBigDecimal(7), rs.getString(8), rs.getDate(9).toLocalDate(),
                rs.getLong(10), true);
    }

    /** Each numbered claim's date, by person and number: what a correction rounds by. */
    private static Map<Long, Map<String, LocalDate>> numberedDates(Connection c, String sheet) throws SQLException {
        Map<Long, Map<String, LocalDate>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, claim_label, claim_date FROM claim WHERE sheet_id = ? AND claim_label IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new HashMap<>()).put(rs.getString(2), rs.getDate(3).toLocalDate());
                }
            }
        }
        return out;
    }

    /** The date a counted claim rounds by: its own, or for a correction the corrected claim's. */
    private static LocalDate roundingDate(Counted cl, Map<Long, Map<String, LocalDate>> numbered) {
        if (cl.corrects() == null) {
            return cl.date();
        }
        return numbered.getOrDefault(cl.personId(), Map.of()).getOrDefault(cl.corrects(), cl.date());
    }

    /**
     * A counted claim's figure: its settled due (late charge frozen in), its stated due (as shown when
     * bound, late charge included), or its due at the rate on its date raised to the sheet's floor, with its late charge (on that floored figure) on top when overdue.
     */
    private static BigDecimal figure(Counted cl, RateController.Chain rates, List<PersonController.GradeFrom> grades,
            ClaimController.Late late, Map<Long, Map<String, LocalDate>> numbered) {
        if (cl.settledDue() != null) {
            return cl.settledDue();
        }
        if (ClaimController.bound(cl.status(), cl.stated())) {
            // Bound as shown at the statement, late charge and floor included.
            return cl.statedDue();
        }
        BigDecimal base = ClaimController.liveDue(cl.amount(), rates.on(PersonController.gradeOn(grades, cl.date()), cl.date(), cl.id()),
                        late.mode(roundingDate(cl, numbered)));
        return late.withCharge(base, cl.amount(), cl.status(), cl.date(), cl.dueBy(), cl.personId(), cl.id());
    }

    /**
     * Each person's due-total of the dates {@code from} to {@code to} (inclusive), by person id, every
     * person on the sheet included (0.00 when they have none): the figures (as they are now) of their
     * claims due by a date in them that counted with the status they had at the end of {@code to} (a claim with
     * no figure adds nothing), as the screen works a person's figure for a period.
     */
    static Map<Long, BigDecimal> dueBetweenByPerson(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                }
            }
        }
        RateController.Chain rates = RateController.chain(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.grades(c, sheet);
        Map<Long, Map<String, LocalDate>> numbered = numberedDates(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COUNTED_COLUMNS
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                        + " WHERE cl.sheet_id = ? AND " + countedWith(statusAsOf(to))
                        + " AND cl.due_by >= ? AND cl.due_by <= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            ps.setDate(3, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Counted cl = counted(rs);
                    BigDecimal f = figure(cl, rates, grades.getOrDefault(cl.personId(), List.of()), late, numbered);
                    if (f != null) {
                        out.merge(cl.personId(), f, BigDecimal::add);
                    }
                }
            }
        }
        return out;
    }

    /**
     * Each person's carried figure for the period of the dates {@code from} to {@code to}, by person id
     * (only people with one): their opening balances pasted for that period, and the figures (as they are now) of their claims that counted with the status
     * they had at the end of {@code to}, then OPEN or PENDING, whose due-by falls in a period of the
     * sheet that ends before {@code from} (a claim with no figure adds nothing), as the screen works a
     * person's carried figure for a period.
     */
    static Map<Long, BigDecimal> carriedByPerson(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        Map<Long, BigDecimal> out = new HashMap<>();
        RateController.Chain rates = RateController.chain(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.grades(c, sheet);
        Map<Long, Map<String, LocalDate>> numbered = numberedDates(c, sheet);
        String then = statusAsOf(to);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COUNTED_COLUMNS
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                        + " WHERE cl.sheet_id = ? AND " + countedWith(then)
                        + " AND " + then + " IN ('OPEN', 'PENDING')"
                        + " AND EXISTS (SELECT 1 FROM period hp WHERE hp.sheet_id = cl.sheet_id"
                        + " AND hp.from_date <= cl.due_by AND cl.due_by <= hp.to_date AND hp.to_date < ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Counted cl = counted(rs);
                    BigDecimal f = figure(cl, rates, grades.getOrDefault(cl.personId(), List.of()), late, numbered);
                    if (f != null) {
                        out.merge(cl.personId(), f, BigDecimal::add);
                    }
                }
            }
        }
        // Opening balances pasted for the period add to it.
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT o.person_id, SUM(o.amount) FROM period_opening o JOIN period p ON p.id = o.period_id"
                        + " WHERE p.sheet_id = ? AND p.from_date = ? AND p.to_date = ? GROUP BY o.person_id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            ps.setDate(3, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.merge(rs.getLong(1), rs.getBigDecimal(2).setScale(2), BigDecimal::add);
                }
            }
        }
        return out;
    }

    /**
     * Each person's open figure at the end of a fiscal year, by person id (only people with one): the
     * figures (as they are now) of their claims that counted with the status they had at the end of
     * {@code lastTo} (the end of the year's last period), then OPEN or PENDING, whose due-by falls in a
     * period of the sheet starting from {@code fyFrom} to {@code fyTo} (a claim with no figure adds nothing).
     */
    static Map<Long, BigDecimal> openAtYearEnd(Connection c, String sheet, LocalDate fyFrom, LocalDate fyTo,
            LocalDate lastTo) throws SQLException {
        Map<Long, BigDecimal> out = new HashMap<>();
        RateController.Chain rates = RateController.chain(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.grades(c, sheet);
        Map<Long, Map<String, LocalDate>> numbered = numberedDates(c, sheet);
        String then = statusAsOf(lastTo);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COUNTED_COLUMNS
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                        + " WHERE cl.sheet_id = ? AND " + countedWith(then)
                        + " AND " + then + " IN ('OPEN', 'PENDING')"
                        + " AND EXISTS (SELECT 1 FROM period hp WHERE hp.sheet_id = cl.sheet_id"
                        + " AND hp.from_date <= cl.due_by AND cl.due_by <= hp.to_date"
                        + " AND hp.from_date >= ? AND hp.from_date <= ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(fyFrom));
            ps.setDate(3, Date.valueOf(fyTo));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Counted cl = counted(rs);
                    BigDecimal f = figure(cl, rates, grades.getOrDefault(cl.personId(), List.of()), late, numbered);
                    if (f != null) {
                        out.merge(cl.personId(), f, BigDecimal::add);
                    }
                }
            }
        }
        return out;
    }

    /**
     * One claim's figure as the screen works it now (whatever its status): its settled due, or its
     * stated due or live due, with its late charge on top when overdue; null when it has none.
     */
    static BigDecimal figureOf(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COUNTED_COLUMNS + " FROM claim cl WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Counted cl = counted(rs);
                return figure(cl, RateController.chain(c, sheet),
                        PersonController.grades(c, sheet).getOrDefault(cl.personId(), List.of()),
                        ClaimController.Late.of(c, sheet), numberedDates(c, sheet));
            }
        }
    }

    /** What a candidate rate for a grade would move: how many claims' dues, and by how much in all. */
    public record Preview(int count, String diff) {
    }

    /**
     * The OPEN and PENDING claims whose person has {@code grade} on the claim's date that would show
     * a different due were {@code pct} the grade's rate on every date: how many, and the sum of new
     * due minus current due (a claim with no due counts as 0.00 for the sum). A claim bound by a
     * statement, or with a settled due, keeps its figure. Reads only.
     */
    static Preview preview(Connection c, String sheet, String grade, BigDecimal pct) throws SQLException {
        RateController.Chain rates = RateController.chain(c, sheet);
        RateController.Chain candidate = rates.withOwn(grade, pct);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.grades(c, sheet);
        Map<Long, Map<String, LocalDate>> numbered = numberedDates(c, sheet);
        int count = 0;
        BigDecimal diff = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COUNTED_COLUMNS + " FROM claim cl WHERE cl.sheet_id = ?"
                        + " AND cl.status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Counted cl = counted(rs);
                    if (cl.settledDue() != null || ClaimController.bound(cl.status(), cl.stated())) {
                        continue;
                    }
                    List<PersonController.GradeFrom> personGrades = grades.getOrDefault(cl.personId(), List.of());
                    if (!Objects.equals(PersonController.gradeOn(personGrades, cl.date()), grade)) {
                        continue;
                    }
                    BigDecimal now = figure(cl, rates, personGrades, late, numbered);
                    BigDecimal then = figure(cl, candidate, personGrades, late, numbered);
                    boolean same = now == null ? then == null : then != null && now.compareTo(then) == 0;
                    if (!same) {
                        count++;
                        diff = diff.add(then == null ? BigDecimal.ZERO : then)
                                .subtract(now == null ? BigDecimal.ZERO : now);
                    }
                }
            }
        }
        return new Preview(count, money(diff));
    }

    /** The sheet's figures as it stands now. */
    static Snapshot current(Connection c, String sheet) throws SQLException {
        return take(c, sheet);
    }

    /**
     * The parts of shared claims: per claim, what its holders take of its figure ({@code given}); per
     * person, what they hold of other people's claims ({@code received}).
     */
    record SharedParts(Map<Long, BigDecimal> given, Map<Long, BigDecimal> received, Map<Long, BigDecimal> receivedSettled,
            Map<Long, BigDecimal> receivedOpen) {
    }

    /** The sheet's shared-claim parts as the rollup counts them now. */
    static SharedParts sharedParts(Connection c, String sheet) throws SQLException {
        return sharedParts(c, sheet, countedClaims(c, sheet), RateController.chain(c, sheet),
                PersonController.grades(c, sheet), ClaimController.Late.of(c, sheet), numberedDates(c, sheet));
    }

    private static SharedParts sharedParts(Connection c, String sheet, Map<Long, List<Counted>> claims,
            RateController.Chain rates, Map<Long, List<PersonController.GradeFrom>> grades, ClaimController.Late late,
            Map<Long, Map<String, LocalDate>> numbered) throws SQLException {
        // A shared claim's holders each take their part (at their own grade's rate); its own person
        // keeps the claim's figure less those parts.
        Map<Long, List<ShareController.Share>> shares = ShareController.sharesOf(c, sheet);
        Map<Long, BigDecimal> given = new HashMap<>();
        Map<Long, BigDecimal> received = new HashMap<>();
        Map<Long, BigDecimal> receivedSettled = new HashMap<>();
        Map<Long, BigDecimal> receivedOpen = new HashMap<>();
        for (List<Counted> own : claims.values()) {
            for (Counted cl : own) {
                List<ShareController.Share> held = shares.get(cl.id());
                if (held == null || !cl.dueCounts()) {
                    continue;
                }
                BigDecimal figure = figure(cl, rates, grades.getOrDefault(cl.personId(), List.of()), late, numbered);
                if (figure == null) {
                    continue;
                }
                for (ShareController.Share sh : held) {
                    BigDecimal share = new BigDecimal(sh.share());
                    BigDecimal part;
                    if (cl.settledDue() != null) {
                        // A settled claim keeps its parts frozen: of its settled due.
                        part = ShareController.part(figure, share);
                    } else {
                        // Each holder's part at the rate of their own grade on the claim's date.
                        String grade = PersonController.gradeOn(grades.getOrDefault(sh.personId(), List.of()), cl.date());
                        part = ShareController.holderPart(cl.amount(), share,
                                rates.on(grade, cl.date(), cl.id()), late.mode(roundingDate(cl, numbered)));
                    }
                    if (part == null) {
                        // Their grade has no rate: a part of 0.00, and no figure of theirs.
                        continue;
                    }
                    given.merge(cl.id(), part, BigDecimal::add);
                    received.merge(sh.personId(), part, BigDecimal::add);
                    if ("SETTLED".equals(cl.status())) {
                        receivedSettled.merge(sh.personId(), part, BigDecimal::add);
                    } else if (ClaimController.isOpen(cl.status())) {
                        receivedOpen.merge(sh.personId(), part, BigDecimal::add);
                    }
                }
            }
        }
        return new SharedParts(given, received, receivedSettled, receivedOpen);
    }

    /** The sheet's claimed claims per person, each marked with whether its due counts. */
    private static Map<Long, List<Counted>> countedClaims(Connection c, String sheet) throws SQLException {
        Map<Long, List<Counted>> claims = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COUNTED_COLUMNS + ", CASE WHEN " + COUNTED_CL + " THEN TRUE ELSE FALSE END"
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                        + " WHERE cl.sheet_id = ? AND " + CLAIMED_CL)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Counted read = counted(rs);
                    boolean dueCounts = rs.getBoolean(11);
                    Counted cl = new Counted(read.personId(), read.status(), read.amount(), read.date(), read.settledDue(),
                            read.stated(), read.statedDue(), read.corrects(), read.dueBy(), read.id(), dueCounts);
                    claims.computeIfAbsent(cl.personId(), k -> new ArrayList<>()).add(cl);
                }
            }
        }
        return claims;
    }

    /** The date of the latest of a person's claims whose due counts; {@code otherwise} when none does. */
    private static LocalDate latestCounted(List<Counted> claims, LocalDate otherwise) {
        LocalDate latest = null;
        for (Counted cl : claims) {
            if (cl.dueCounts() && (latest == null || cl.date().isAfter(latest))) {
                latest = cl.date();
            }
        }
        return latest == null ? otherwise : latest;
    }

    private static Snapshot take(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        RateController.Chain rates = RateController.chain(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.grades(c, sheet);
        Map<Long, Map<String, LocalDate>> numbered = numberedDates(c, sheet);
        SettingController.Values settings = SettingController.values(c, sheet);
        // The cap covers a person's due-total plus their cut total.
        Map<Long, BigDecimal> cuts = PoolController.cutsByPerson(c, sheet);
        Map<Long, List<Counted>> claims = countedClaims(c, sheet);
        SharedParts parts = sharedParts(c, sheet, claims, rates, grades, late, numbered);
        Map<Long, BigDecimal> given = parts.given();
        Map<Long, BigDecimal> received = parts.received();
        Map<Long, Figures> people = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO.setScale(2);
        List<BigDecimal> dueFigures = new ArrayList<>();
        List<BigDecimal> overdueFigures = new ArrayList<>();
        int sheetOverdueCount = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<PersonController.GradeFrom> personGrades = grades.getOrDefault(id, List.of());
                    BigDecimal claimed = BigDecimal.ZERO.setScale(2);
                    BigDecimal due = BigDecimal.ZERO.setScale(2);
                    BigDecimal overdue = BigDecimal.ZERO.setScale(2);
                    String gradeToday = PersonController.gradeOn(personGrades, today);
                    // A grade whose rate ran out by today: a claim's due at a rate it had before is a
                    // figure of its own.
                    boolean ended = rates.ended(gradeToday, today);
                    boolean kept = false;
                    BigDecimal settled = BigDecimal.ZERO.setScale(2);
                    // The person's settled- and open-totals: their SETTLED, and OPEN and PENDING, figures less parts given.
                    BigDecimal settledTotal = parts.receivedSettled().getOrDefault(id, BigDecimal.ZERO).setScale(2);
                    BigDecimal openTotal = parts.receivedOpen().getOrDefault(id, BigDecimal.ZERO).setScale(2);
                    int overdueCount = 0;
                    for (Counted cl : claims.getOrDefault(id, List.of())) {
                        // Claimed leaves out corrections (a negative amount); their due still counts.
                        if (cl.amount().signum() >= 0) {
                            claimed = claimed.add(cl.amount());
                        }
                        // A claim not counted (deferred, retired) counts in claimed only.
                        if (!cl.dueCounts()) {
                            continue;
                        }
                        BigDecimal figure = figure(cl, rates, personGrades, late, numbered);
                        // A figure of its own: settled, stated, or due at another grade (the one in
                        // force on the claim's date).
                        kept |= cl.settledDue() != null || (ClaimController.bound(cl.status(), cl.stated()) && figure != null) || (figure != null
                                && (ended || !Objects.equals(PersonController.gradeOn(personGrades, cl.date()), gradeToday)));
                        // Overdue: open and its due-by plus its grace before today (never capped).
                        boolean isOverdue = ClaimController.isOpen(cl.status()) && late.overdue(cl.personId(), cl.date(), cl.dueBy());
                        if (isOverdue) {
                            overdueCount++;
                        }
                        if (figure != null) {
                            BigDecimal own = figure.subtract(given.getOrDefault(cl.id(), BigDecimal.ZERO));
                            due = due.add(own);
                            if ("SETTLED".equals(cl.status())) {
                                settledTotal = settledTotal.add(own);
                            } else if (ClaimController.isOpen(cl.status())) {
                                openTotal = openTotal.add(own);
                            }
                            if (isOverdue) {
                                overdue = overdue.add(figure);
                            }
                            // The score's settled figures leave out corrections.
                            if ("SETTLED".equals(cl.status()) && cl.corrects() == null) {
                                settled = settled.add(figure);
                            }
                        }
                    }
                    // The parts of other people's claims they hold a share of are figures of their own.
                    BigDecimal part = received.get(id);
                    if (part != null) {
                        due = due.add(part);
                        kept = true;
                    }
                    overdueFigures.add(overdue);
                    sheetOverdueCount += overdueCount;
                    boolean na = rates.on(gradeToday, today) == null && !kept;
                    // Their cap: the one in force on the date of their latest claim that counts (today when none does).
                    LocalDate capDate = latestCounted(claims.getOrDefault(id, List.of()), today);
                    BigDecimal cap = settings.money(SettingController.CAP, capDate);
                    due = SettingController.capped(due, SettingController.capLessCut(cap, cuts.get(id)));
                    claimedTotal = claimedTotal.add(claimed);
                    if (!na) {
                        dueFigures.add(due);
                    }
                    people.put(id, new Figures(rs.getString(2), money(claimed), na ? NA : money(due), money(overdue),
                            score(settled, overdueCount), money(settledTotal), money(openTotal),
                            money(cuts.getOrDefault(id, BigDecimal.ZERO).setScale(2))));
                }
            }
        }
        return new Snapshot(sheet, people, money(claimedTotal), money(trimmedSum(dueFigures)),
                money(trimmedSum(overdueFigures)), sheetOverdueCount);
    }

    /** The claim statuses the consolidated figures are given per (and the grades: the sheet's own,
     *  then any other a descendant has). */
    private static final List<String> STATUSES = List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /**
     * The figures of a sheet's descendants added up: how many people, and their due- and overdue-totals;
     * per grade, the due-totals of the people on it today (retired people left out); per status, how
     * many claims are in it; how many overdue claims count; and each person's own due-total (n/a left out), overdue-total and name and
     * aliases (as names are compared), for the screen to trim once over the whole tree and count each
     * person once.
     */
    public record Descendants(int people, String dueTotal, String overdueTotal, Map<String, String> gradeDueTotals,
            Map<String, Integer> statusCounts, List<String> dueFigures, List<String> overdueFigures,
            List<List<String>> peopleKeys, int overdueCount, List<String> settledFigures, List<String> openFigures,
            List<String> cutFigures) {
    }

    /**
     * The sheet's descendants' figures added up, each sheet's due- and overdue-total as that sheet
     * shows it (zeros when it has no children). Reads only.
     */
    static Descendants descendants(Connection c, String sheet) throws SQLException {
        int count = 0;
        int overdueCount = 0;
        BigDecimal due = BigDecimal.ZERO.setScale(2);
        BigDecimal overdue = BigDecimal.ZERO.setScale(2);
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        for (String g : GradeController.grades(c, sheet)) {
            gradeDue.put(g, BigDecimal.ZERO.setScale(2));
        }
        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        for (String st : STATUSES) {
            statusCounts.put(st, 0);
        }
        List<String> dueFigures = new ArrayList<>();
        List<String> overdueFigures = new ArrayList<>();
        List<List<String>> peopleKeys = new ArrayList<>();
        List<String> settledFigures = new ArrayList<>();
        List<String> openFigures = new ArrayList<>();
        List<String> cutFigures = new ArrayList<>();
        for (String d : SheetController.descendants(c, sheet)) {
            Snapshot s = take(c, d);
            count += s.people().size();
            overdueCount += s.overdueCount();
            // Each person's own figures, for the screen to trim once over the whole tree.
            for (Figures f : s.people().values()) {
                if (!NA.equals(f.dueTotal())) {
                    dueFigures.add(f.dueTotal());
                }
                overdueFigures.add(f.overdueTotal());
                settledFigures.add(f.settledTotal());
                openFigures.add(f.openTotal());
                cutFigures.add(f.cutTotal());
            }
            peopleKeys.addAll(nameKeys(c, d, s.people().keySet()));
            due = due.add(new BigDecimal(s.dueTotal()));
            overdue = overdue.add(new BigDecimal(s.overdueTotal()));
            gradeDue(c, d, s).forEach((g, v) -> gradeDue.merge(g, v, BigDecimal::add));
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT status, COUNT(*) FROM claim WHERE sheet_id = ? GROUP BY status")) {
                ps.setString(1, d);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        statusCounts.merge(rs.getString(1), rs.getInt(2), Integer::sum);
                    }
                }
            }
        }
        Map<String, String> gradeDueTotals = new LinkedHashMap<>();
        gradeDue.forEach((g, v) -> gradeDueTotals.put(g, money(v)));
        return new Descendants(count, money(due), money(overdue), gradeDueTotals, statusCounts, dueFigures,
                overdueFigures, peopleKeys, overdueCount, settledFigures, openFigures, cutFigures);
    }

    /**
     * Per grade of the sheet, the due-totals of the sheet's people on it today, retired people and n/a
     * left out, as the sheet's summary shows them.
     */
    private static Map<String, BigDecimal> gradeDue(Connection c, String sheet, Snapshot s) throws SQLException {
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        for (String g : GradeController.grades(c, sheet)) {
            gradeDue.put(g, BigDecimal.ZERO.setScale(2));
        }
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.grades(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    Figures f = s.people().get(id);
                    if (f == null || NA.equals(f.dueTotal())) {
                        continue;
                    }
                    String grade = PersonController.gradeOn(grades.getOrDefault(id, List.of()), today);
                    if (grade != null && gradeDue.containsKey(grade)) {
                        gradeDue.merge(grade, new BigDecimal(f.dueTotal()), BigDecimal::add);
                    }
                }
            }
        }
        return gradeDue;
    }

    /** The sheet's summary due-total per grade (two decimals); 404 when there is no such sheet. Reads only. */
    static Map<String, String> gradeDueTotals(Connection c, String sheet) throws SQLException {
        Snapshot s = take(c, sheet);
        Map<String, String> out = new LinkedHashMap<>();
        gradeDue(c, sheet, s).forEach((g, v) -> out.put(g, money(v)));
        return out;
    }

    /** Each of the people's name and aliases as names are compared, in the people's order. */
    private static List<List<String>> nameKeys(Connection c, String sheet, java.util.Collection<Long> ids)
            throws SQLException {
        Map<Long, List<String>> keys = new LinkedHashMap<>();
        for (Long id : ids) {
            keys.put(id, new ArrayList<>());
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name_key FROM person WHERE sheet_id = ?"
                        + " UNION ALL SELECT person_id, alias_key FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<String> k = keys.get(rs.getLong(1));
                    if (k != null && rs.getString(2) != null) {
                        k.add(rs.getString(2));
                    }
                }
            }
        }
        return new ArrayList<>(keys.values());
    }

    /** Figures added up, leaving out the single highest and single lowest when there are three or more. */
    static BigDecimal trimmedSum(List<BigDecimal> figures) {
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        for (BigDecimal f : figures) {
            sum = sum.add(f);
        }
        if (figures.size() >= 3) {
            BigDecimal lo = figures.get(0);
            BigDecimal hi = figures.get(0);
            for (BigDecimal f : figures) {
                lo = f.compareTo(lo) < 0 ? f : lo;
                hi = f.compareTo(hi) > 0 ? f : hi;
            }
            sum = sum.subtract(lo).subtract(hi);
        }
        return sum;
    }

    private static String money(BigDecimal v) {
        return v.setScale(2).toPlainString();
    }
}
