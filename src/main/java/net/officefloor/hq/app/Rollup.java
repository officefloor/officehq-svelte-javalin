package net.officefloor.hq.app;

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
import java.util.Set;

/**
 * The figures of a sheet — each person's claimed (corrections left out) and due-total, and the sheet's claimed-total and
 * due-total — worked out as the screen shows them. A change takes a {@link #before} snapshot inside
 * its transaction, makes its change and writes its own audit lines, then calls {@link #audit} to
 * follow them with one ROLLUP line per person whose figures (claimed, due-total or overdue-total) moved (people in the order they were
 * added; a new person counts as moved) and, when the sheet's totals moved, one TOTALS line.
 */
public final class Rollup {

    private Rollup() {
    }

    /**
     * Whether claim {@code cl} is deferred: OPEN (or SETTLED while a statement bound it) and deferred to a
     * date after the sheet's today (the real date when the sheet has none set), and not bound by a statement:
     * a deferral takes effect only once the binding ends (the statement is cancelled, or the next one leaves
     * the claim unbound). Declared before {@link #COUNTS}, which uses it.
     */
    static final String DEFERRED_SQL = "(cl.status IN ('OPEN', 'SETTLED') AND NOT cl.stated AND cl.deferred_until IS NOT NULL "
            + "AND cl.deferred_until > COALESCE((SELECT s.today FROM sheet s WHERE s.id = cl.sheet_id), CURRENT_DATE))";

    /**
     * The claims that count in a live total, over claim {@code cl} joined to its person {@code p}:
     * SETTLED ones, OPEN or PENDING ones bound by a statement (whatever their date), and other OPEN or PENDING
     * ones whose person has not reached their retirement date (a hold, of the claim or its person, leaves
     * every total alone: it only takes a person's cut out of the pools) ({@link #RETIRED_SQL}); never a claim still deferred ({@link #DEFERRED_SQL}).
     */
    static final String COUNTS;

    /**
     * The claims whose amount counts in claimed, over claim {@code cl}: the same as those that count in a
     * live total ({@link #COUNTS}).
     */
    static final String CLAIMED;

    /**
     * Whether claim {@code cl}'s person has reached their retirement date: the sheet's today (the real
     * date when the sheet has none set) on or after it.
     */
    static final String RETIRED_SQL = "EXISTS (SELECT 1 FROM person rp WHERE rp.id = cl.person_id "
            + "AND rp.retired_from IS NOT NULL "
            + "AND rp.retired_from <= COALESCE((SELECT s.today FROM sheet s WHERE s.id = cl.sheet_id), CURRENT_DATE))";

    static {
        COUNTS = "(NOT " + DEFERRED_SQL + " AND (cl.status = 'SETTLED' OR (cl.status IN ('OPEN', 'PENDING') AND cl.stated) "
                + "OR (cl.status IN ('OPEN', 'PENDING') AND NOT " + RETIRED_SQL + ")))";
        CLAIMED = "(NOT " + DEFERRED_SQL + " AND (cl.status = 'SETTLED' OR (cl.status IN ('OPEN', 'PENDING') AND cl.stated) "
                + "OR (cl.status IN ('OPEN', 'PENDING') AND NOT " + RETIRED_SQL + ")))";
    }

    /**
     * The status claim {@code cl} had at the end of a day (the statement's first parameter), as its
     * status log records it: the last status logged on or before that day; null when the claim was
     * added after it.
     */
    private static final String STATUS_AT_END = "(SELECT l.status FROM claim_log l WHERE l.claim_id = cl.id "
            + "AND l.sheet_id = cl.sheet_id AND l.on_date <= ? ORDER BY l.id DESC LIMIT 1)";

    /**
     * One person's figures: the due-total is null when it is n/a. {@code settled} is the dues of their
     * counting SETTLED claims that correct nothing and {@code overdueCount} the number of their counting overdue claims (for
     * their score).
     */
    private record Figures(String name, BigDecimal claimed, BigDecimal due, BigDecimal overdue,
            BigDecimal settled, int overdueCount, BigDecimal settledTotal, BigDecimal openTotal, BigDecimal cut) {

        /** Their score: settled / 100, minus 5 per overdue claim, rounded half to even to a whole number. */
        BigDecimal score() {
            return settled.movePointLeft(2).subtract(BigDecimal.valueOf(5L * overdueCount))
                    .setScale(0, java.math.RoundingMode.HALF_EVEN);
        }
    }

    /** The figures of a sheet at one moment. */
    public static final class Snapshot {
        private final Map<Long, Figures> people;
        private final BigDecimal claimedTotal;
        private final BigDecimal dueTotal;
        private final BigDecimal overdueTotal;

        private Snapshot(Map<Long, Figures> people, BigDecimal claimedTotal, BigDecimal dueTotal,
                BigDecimal overdueTotal) {
            this.people = people;
            this.claimedTotal = claimedTotal;
            this.dueTotal = dueTotal;
            this.overdueTotal = overdueTotal;
        }
    }

    /**
     * Locks the sheet row (so changes to one sheet follow one another and their figures are told in
     * order) and takes the sheet's figures before the change.
     */
    public static Snapshot before(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
        // Anything not yet in the history was changed while the sheet stood as it does now.
        History.record(c, sheet);
        return take(c, sheet);
    }

    /** Writes the ROLLUP and TOTALS lines for what the change moved since {@code before}. */
    public static void audit(Connection c, String sheet, String user, Snapshot before) throws SQLException {
        History.record(c, sheet);
        Snapshot after = take(c, sheet);
        for (Map.Entry<Long, Figures> e : after.people.entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people.get(e.getKey());
            if (was != null && same(was.claimed, now.claimed) && same(was.due, now.due)
                    && same(was.overdue, now.overdue)) {
                continue;
            }
            Audit.change("ROLLUP", sheet, user, "person=" + now.name, "claimed=" + show(now.claimed),
                    "due-total=" + show(now.due), "overdue-total=" + show(now.overdue));
        }
        if (!same(before.claimedTotal, after.claimedTotal) || !same(before.dueTotal, after.dueTotal)
                || !same(before.overdueTotal, after.overdueTotal)) {
            Audit.change("TOTALS", sheet, user, "claimed-total=" + show(after.claimedTotal),
                    "due-total=" + show(after.dueTotal), "overdue-total=" + show(after.overdueTotal));
        }
        alerts(c, sheet, user, before, after);
    }

    /**
     * Writes one ALERT line, in list order, per person whose due-total went from at or below the
     * sheet's alert threshold (or no due-total) to above it; none while the threshold is off.
     */
    private static void alerts(Connection c, String sheet, String user, Snapshot before, Snapshot after)
            throws SQLException {
        BigDecimal threshold = SettingsController.alertThreshold(c, sheet);
        if (threshold == null) {
            return;
        }
        for (Map.Entry<Long, Figures> e : after.people.entrySet()) {
            Figures now = e.getValue();
            Figures was = before == null ? null : before.people.get(e.getKey());
            boolean wasAbove = was != null && was.due != null && was.due.compareTo(threshold) > 0;
            if (!wasAbove && now.due != null && now.due.compareTo(threshold) > 0) {
                Audit.change("ALERT", sheet, user, "name=" + now.name, "due-total=" + show(now.due));
            }
        }
    }

    /** Writes a ROLLUP line for every person on the sheet, in list order, then its TOTALS line. */
    public static void auditAll(Connection c, String sheet, String user) throws SQLException {
        History.record(c, sheet);
        Snapshot now = take(c, sheet);
        for (Figures f : now.people.values()) {
            Audit.change("ROLLUP", sheet, user, "person=" + f.name, "claimed=" + show(f.claimed),
                    "due-total=" + show(f.due), "overdue-total=" + show(f.overdue));
        }
        Audit.change("TOTALS", sheet, user, "claimed-total=" + show(now.claimedTotal),
                "due-total=" + show(now.dueTotal), "overdue-total=" + show(now.overdueTotal));
        alerts(c, sheet, user, null, now);
    }

    /**
     * Writes one SNAPSHOT line per person, in list order, with their due-total in {@code at}, and
     * keeps each as one of the person's snapshot lines for the day being left ({@code day}).
     */
    public static void snapshot(Connection c, String sheet, String user, Snapshot at, LocalDate day)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_snapshot (sheet_id, person_id, on_date, due_total) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, Figures> e : at.people.entrySet()) {
                Figures f = e.getValue();
                ps.setString(1, sheet);
                ps.setLong(2, e.getKey());
                ps.setDate(3, java.sql.Date.valueOf(day));
                ps.setBigDecimal(4, f.due == null ? null : f.due.setScale(2));
                ps.executeUpdate();
                Audit.change("SNAPSHOT", sheet, user, "name=" + f.name, "due-total=" + show(f.due));
            }
        }
    }

    /** Writes one SCORE line per person, in list order, with their score in {@code at}. */
    public static void scores(String sheet, String user, Snapshot at) {
        for (Figures f : at.people.values()) {
            Audit.change("SCORE", sheet, user, "name=" + f.name, "score=" + f.score().toPlainString());
        }
    }

    /** Each person's snapshot lines on the sheet (or only {@code personId}'s), oldest first, as "day due-total". */
    public static Map<Long, List<String>> snapshotLines(Connection c, String sheet, Long personId)
            throws SQLException {
        Map<Long, List<String>> lines = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, on_date, due_total FROM person_snapshot WHERE sheet_id = ?"
                        + (personId == null ? "" : " AND person_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (personId != null) {
                ps.setLong(2, personId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(rs.getDate(2).toLocalDate() + " " + show(rs.getBigDecimal(3)));
                }
            }
        }
        return lines;
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? Objects.equals(a, b) : a.compareTo(b) == 0;
    }

    private static String show(BigDecimal value) {
        return value == null ? "n/a" : value.setScale(2).toPlainString();
    }

    /**
     * A rate of a grade; {@code level} is 0 for the sheet's own, 1 for its parent's, and so on. {@code pct}
     * and {@code to} are its newest version (the one in force); {@code after} is null when that version
     * applies to every claim, or for a forward-only one the highest claim id when it was saved (only a
     * claim with a greater id uses it). {@code older} are its replaced versions, newest first.
     */
    record Rate(String grade, BigDecimal pct, LocalDate from, LocalDate to, int level, Long after, List<Version> older) {
        Rate(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
            this(grade, pct, from, to, 0, null, List.of());
        }

        Rate atLevel(int level) {
            return new Rate(grade, pct, from, to, level, after, older);
        }

        /**
         * The version a claim uses: the newest one it may use (one applying to every claim, or a
         * forward-only one saved before the claim was added); null when it may use none. A null claim
         * (the rate in force, without regard to forward-only rates) uses the newest.
         */
        Rate seenBy(Long claim) {
            if (claim == null || after == null || claim > after) {
                return this;
            }
            for (Version v : older) {
                if (v.after() == null || claim > v.after()) {
                    return new Rate(grade, v.pct(), from, v.to(), level, v.after(), List.of());
                }
            }
            return null;
        }
    }

    /** A replaced version of a rate: its percent, to-date and forward-only mark (see {@link Rate}). */
    record Version(BigDecimal pct, LocalDate to, Long after) {
    }

    /** The rates given, followed by those of the sheet's ancestors (see RateController#ancestors), each at its level. */
    static List<Rate> withAncestors(Connection c, String sheet, List<Rate> own, LocalDate asOf) throws SQLException {
        List<Rate> all = new ArrayList<>(own);
        int level = 0;
        for (String ancestor : RateController.ancestors(c, sheet)) {
            level++;
            List<Rate> theirs = asOf == null ? ownRates(c, ancestor) : History.ratesAsOf(c, ancestor, asOf);
            for (Rate r : theirs) {
                all.add(r.atLevel(level));
            }
        }
        return all;
    }

    /** A sheet's headline figures as its screen shows them: people, due-total and overdue-total, and
     *  how many of its counting claims are overdue (as the rollup's overdue count). */
    public record Totals(int people, BigDecimal dueTotal, BigDecimal overdueTotal, int overdueCount) {
    }

    /** The sheet's people count, due-total and overdue-total, worked out as {@link #audit} does. */
    public static Totals totals(Connection c, String sheet) throws SQLException {
        Snapshot s = take(c, sheet);
        return new Totals(s.people.size(), s.dueTotal, s.overdueTotal,
                s.people.values().stream().mapToInt(Figures::overdueCount).sum());
    }

    /**
     * Per grade (in force on the sheet's today), the due-totals of the people on it, retired people
     * (any with a retirement date) left out, as their rows show them (n/a adds nothing); and per
     * status, how many claims on the sheet have it.
     */
    public record Breakdown(Map<String, BigDecimal> gradeDue, Map<String, Integer> statusCount) {
    }

    public static final List<String> STATUSES = List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /** The sheet's {@link Breakdown}. */
    public static Breakdown breakdown(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<PersonController.Dated>> grades = PersonController.gradesOn(c, sheet);
        Map<Long, Boolean> retired = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, retired_from FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.put(rs.getLong(1), rs.getObject(2) != null);
                }
            }
        }
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        for (String g : GradeController.all(c, sheet)) {
            gradeDue.put(g, BigDecimal.ZERO);
        }
        for (Map.Entry<Long, Figures> e : take(c, sheet).people.entrySet()) {
            if (retired.getOrDefault(e.getKey(), false) || e.getValue().due() == null) {
                continue;
            }
            String grade = gradeOn(grades, e.getKey(), today);
            if (grade != null && gradeDue.containsKey(grade)) {
                gradeDue.merge(grade, e.getValue().due(), BigDecimal::add);
            }
        }
        Map<String, Integer> statusCount = new LinkedHashMap<>();
        for (String st : STATUSES) {
            statusCount.put(st, 0);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, COUNT(*) FROM claim WHERE sheet_id = ? GROUP BY status")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    statusCount.merge(rs.getString(1), rs.getInt(2), Integer::sum);
                }
            }
        }
        return new Breakdown(gradeDue, statusCount);
    }

    /** One person's live due-total as their row shows it (null when n/a). */
    public record PersonDue(long id, String name, BigDecimal due) {
    }

    /**
     * One person's figures as their row shows them, with the keys their name and aliases are compared
     * by (lower-cased): their due-total (null when n/a), overdue-total, settled-total, open-total and cut total.
     */
    public record PersonFigures(Set<String> keys, BigDecimal due, BigDecimal overdue, BigDecimal settled,
            BigDecimal open, BigDecimal cut) {
    }

    /** Each person's {@link PersonFigures} on the sheet, in list order. */
    public static List<PersonFigures> personFigures(Connection c, String sheet) throws SQLException {
        Map<Long, Set<String>> aliases = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id, alias_key FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.computeIfAbsent(rs.getLong(1), k -> new java.util.LinkedHashSet<>()).add(rs.getString(2));
                }
            }
        }
        List<PersonFigures> all = new ArrayList<>();
        for (Map.Entry<Long, Figures> e : take(c, sheet).people.entrySet()) {
            Set<String> keys = new java.util.LinkedHashSet<>();
            keys.add(e.getValue().name().trim().toLowerCase(java.util.Locale.ROOT));
            keys.addAll(aliases.getOrDefault(e.getKey(), Set.of()));
            Figures f = e.getValue();
            all.add(new PersonFigures(keys, f.due(), f.overdue(), f.settledTotal(), f.openTotal(), f.cut()));
        }
        return all;
    }

    /** Each person's live due-total on the sheet, in list order. */
    public static List<PersonDue> personDues(Connection c, String sheet) throws SQLException {
        List<PersonDue> all = new ArrayList<>();
        for (Map.Entry<Long, Figures> e : take(c, sheet).people.entrySet()) {
            all.add(new PersonDue(e.getKey(), e.getValue().name(), e.getValue().due()));
        }
        return all;
    }

    private static Snapshot take(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        List<Rate> rates = rates(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        Map<Long, LocalDate> latest = new HashMap<>();
        Map<Long, BigDecimal> cuts = PoolController.cutTotals(c, sheet);
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<PersonController.Dated>> grades = PersonController.gradesOn(c, sheet);
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM person WHERE sheet_id = ? ORDER BY " + PersonController.LIST_ORDER)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.put(rs.getLong(1), rs.getString(2));
                }
            }
        }
        Map<Long, BigDecimal> claimed = new LinkedHashMap<>();
        Map<Long, BigDecimal> due = new LinkedHashMap<>();
        Map<Long, Boolean> anyFixed = new LinkedHashMap<>();
        Map<Long, BigDecimal> overdue = new LinkedHashMap<>();
        Map<Long, BigDecimal> settled = new LinkedHashMap<>();
        Map<Long, Integer> overdueCount = new LinkedHashMap<>();
        // The settled-total and open-total as the rows show them: each counting claim's own part (and each held part) by its status.
        Map<Long, BigDecimal> settledTotal = new LinkedHashMap<>();
        Map<Long, BigDecimal> openTotal = new LinkedHashMap<>();
        Map<Long, List<long[]>> shares = shares(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, cl.amount, cl.claim_date, cl.due, cl.stated, cl.stated_due, cl.status, "
                        + ClaimController.ROUND_DATE + ", cl.due_by, cl.corrects, cl.id, cl.waived, " + COUNTS + " FROM claim cl "
                        + "JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.sheet_id = ? AND " + CLAIMED)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long person = rs.getLong(1);
                    BigDecimal amount = rs.getBigDecimal(2);
                    BigDecimal fixed = rs.getBigDecimal(4);
                    boolean stated = rs.getBoolean(5);
                    String grade = gradeOn(grades, person, rs.getDate(3).toLocalDate());
                    LocalDate roundDate = rs.getDate(8).toLocalDate();
                    BigDecimal figure = fixed != null ? fixed
                            : stated ? rs.getBigDecimal(6)
                            : liveDue(rates, grade, amount, rs.getDate(3).toLocalDate(), late.rounding(roundDate), rs.getLong(11));
                    // A claim dated under another grade than today's keeps its live figure too.
                    boolean otherGrade = !java.util.Objects.equals(grade, gradeOn(grades, person, today));
                    LocalDate lateFrom = late.lateFrom(grade, rs.getDate(3).toLocalDate(), rs.getDate(9).toLocalDate());
                    // A statement binds the due as shown, late charge included.
                    BigDecimal shown = fixed != null ? fixed
                            : stated ? figure
                            : ClaimController.dueOf(figure, amount, ClaimController.lateStatus(rs.getString(7), rs.getBoolean(12)), rs.getDate(3).toLocalDate(),
                                    lateFrom, rs.getDate(8).toLocalDate(), late);
                    // Claimed leaves out corrections: only claims that do not correct another add up.
                    if (rs.getObject(10) == null) {
                        claimed.merge(person, amount, BigDecimal::add);
                    }
                    // Only a claim that counts in a live total reaches the due figures.
                    if (!rs.getBoolean(13)) {
                        continue;
                    }
                    // The person's cap is the one in force on the date of their latest claim that counts.
                    latest.merge(person, rs.getDate(3).toLocalDate(), (a, b) -> a.isAfter(b) ? a : b);
                    // Overdue: OPEN or PENDING with its due-by plus its grade's grace before today; its due (n/a adds nothing) counts.
                    String status = rs.getString(7);
                    if (("OPEN".equals(status) || "PENDING".equals(status)) && lateFrom.isBefore(today)) {
                        overdueCount.merge(person, 1, Integer::sum);
                        if (shown != null) {
                            overdue.merge(person, shown, BigDecimal::add);
                        }
                    }
                    // The score's settled figures leave out corrections: only SETTLED claims that correct nothing.
                    if ("SETTLED".equals(status) && shown != null && rs.getObject(10) == null) {
                        settled.merge(person, shown, BigDecimal::add);
                    }
                    // A shared claim's holders each take their part of it; its own person keeps the rest of its due.
                    BigDecimal own = shown == null ? BigDecimal.ZERO : shown;
                    if (shown != null) {
                        LocalDate date = rs.getDate(3).toLocalDate();
                        for (long[] h : shares.getOrDefault(rs.getLong(11), List.of())) {
                            if (!names.containsKey(h[0])) {
                                continue;
                            }
                            BigDecimal part = holderPart(shown, fixed, amount, BigDecimal.valueOf(h[1], 2),
                                    pct(rates, gradeOn(grades, h[0], date), date, rs.getLong(11)), late.rounding(roundDate));
                            if (part == null) {
                                continue;
                            }
                            own = own.subtract(part);
                            due.merge(h[0], part, BigDecimal::add);
                            byStatus(status, h[0], part, settledTotal, openTotal);
                            anyFixed.merge(h[0], true, Boolean::logicalOr);
                        }
                    }
                    due.merge(person, own, BigDecimal::add);
                    byStatus(status, person, own, settledTotal, openTotal);
                    // So does one dated on or before today under a rate that has since ended.
                    boolean past = !rs.getDate(3).toLocalDate().isAfter(today);
                    anyFixed.merge(person, figure != null && (fixed != null || stated || otherGrade || past), Boolean::logicalOr);
                }
            }
        }
        Map<Long, Figures> people = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO;
        List<BigDecimal> dueFigures = new ArrayList<>();
        List<BigDecimal> overdueFigures = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            long id = e.getKey();
            BigDecimal personClaimed = claimed.getOrDefault(id, BigDecimal.ZERO);
            // As the due-total is shown: n/a when the grade in force today has no rate today and no claim
            // keeps a figure (settled, stated, dated under another grade, or dated on or before today).
            BigDecimal personDue = pct(rates, gradeOn(grades, id, today), today) == null && !anyFixed.getOrDefault(id, false)
                    ? null : SettingsController.capped(due.getOrDefault(id, BigDecimal.ZERO),
                            SettingsController.capLess(late.settings().cap(latest.getOrDefault(id, today)),
                                    cuts.getOrDefault(id, BigDecimal.ZERO)));
            BigDecimal personOverdue = overdue.getOrDefault(id, BigDecimal.ZERO);
            people.put(id, new Figures(e.getValue(), personClaimed, personDue, personOverdue,
                    settled.getOrDefault(id, BigDecimal.ZERO), overdueCount.getOrDefault(id, 0),
                    settledTotal.getOrDefault(id, BigDecimal.ZERO), openTotal.getOrDefault(id, BigDecimal.ZERO),
                    cuts.getOrDefault(id, BigDecimal.ZERO)));
            overdueFigures.add(personOverdue);
            claimedTotal = claimedTotal.add(personClaimed);
            if (personDue != null) {
                dueFigures.add(personDue);
            }
        }
        return new Snapshot(people, claimedTotal, trimmedSum(dueFigures), trimmedSum(overdueFigures));
    }

    /** Adds a claim's part to its person's settled-total (SETTLED) or open-total (OPEN or PENDING). */
    private static void byStatus(String status, long person, BigDecimal part, Map<Long, BigDecimal> settledTotal,
            Map<Long, BigDecimal> openTotal) {
        if ("SETTLED".equals(status)) {
            settledTotal.merge(person, part, BigDecimal::add);
        } else if ("OPEN".equals(status) || "PENDING".equals(status)) {
            openTotal.merge(person, part, BigDecimal::add);
        }
    }

    /** A holder's part of a claim's due: the due times their share divided by 100, rounded half to even. */
    static BigDecimal part(BigDecimal due, BigDecimal share) {
        return due.multiply(share).movePointLeft(2).setScale(2, java.math.RoundingMode.HALF_EVEN);
    }

    /**
     * A holder's part of a shared claim: its amount times their share divided by 100, times the rate of the
     * holder's own grade in force on the claim's date ({@code pct}) divided by 100, rounded like the claim
     * ({@code mode}); null (0.00) when their grade has no rate. A settled claim ({@code fixed} its fixed due)
     * keeps its parts as frozen: its due times their share divided by 100.
     */
    static BigDecimal holderPart(BigDecimal shown, BigDecimal fixed, BigDecimal amount, BigDecimal share,
            BigDecimal pct, java.math.RoundingMode mode) {
        if (fixed != null) {
            return part(shown, share);
        }
        if (pct == null) {
            return null;
        }
        return amount.multiply(share).multiply(pct).movePointLeft(4).setScale(2, mode);
    }

    /** Each claim's shares on the sheet: {holder's person id, share in hundredths}. */
    static Map<Long, List<long[]>> shares(Connection c, String sheet) throws SQLException {
        Map<Long, List<long[]>> all = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, person_id, share FROM claim_share WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    all.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new long[] {rs.getLong(2), rs.getBigDecimal(3).movePointRight(2).longValueExact()});
                }
            }
        }
        return all;
    }

    /**
     * People's figures added up, leaving out the single highest and the single lowest when three or
     * more people have a figure.
     */
    static BigDecimal trimmedSum(List<BigDecimal> figures) {
        BigDecimal sum = figures.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (figures.size() < 3) {
            return sum;
        }
        BigDecimal max = figures.stream().max(BigDecimal::compareTo).orElseThrow();
        BigDecimal min = figures.stream().min(BigDecimal::compareTo).orElseThrow();
        return sum.subtract(max).subtract(min);
    }

    /**
     * A period's due-total as the screen shows it: the figures (as shown now) of the claims due by from
     * {@code from} to {@code to}, both inclusive, that count by the status they had at the end of
     * {@code to} as their status log records it (SETTLED, OPEN or PENDING bound by a statement, and OPEN or
     * PENDING whose person has not retired; never one still deferred, nor one added after {@code to}), added
     * up; a figure that is n/a adds nothing.
     */
    public static BigDecimal periodDue(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        BigDecimal total = BigDecimal.ZERO;
        for (BigDecimal due : periodDueByPerson(c, sheet, from, to).values()) {
            total = total.add(due);
        }
        return total.setScale(2);
    }

    /**
     * Each person's due-total for a period, as {@link #periodDue} works it out, for every person on the
     * sheet (0.00 for one with no claim that counts in it), people in the order they were added.
     */
    public static Map<Long, BigDecimal> periodDueByPerson(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        return byPerson(c, sheet, from, to, false);
    }

    /**
     * Each person's carried figure for a period, as the screen shows it: the figures (as shown now) of
     * their claims that count which belong to a period ending before {@code from} (their due-by falls in
     * one) and were still OPEN or PENDING at the end of {@code to} by their status log, under the same
     * rules as {@link #periodDueByPerson}, added up; for every person on the sheet (0.00 for one with
     * none), people in the order they were added.
     */
    public static Map<Long, BigDecimal> periodCarriedByPerson(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        return byPerson(c, sheet, from, to, true, null, null);
    }

    /**
     * Each person's open figure at the end of {@code yearTo}: the figures (as shown now) of their claims
     * that count which belong to a period starting from {@code yearFrom} to {@code yearTo} (their due-by
     * falls in one) and were still OPEN or PENDING at the end of {@code end} by their status log, under
     * the same rules as {@link #periodCarriedByPerson} (no opening balance added); for every person on
     * the sheet, people in the order they were added.
     */
    public static Map<Long, BigDecimal> openAtEndByPerson(Connection c, String sheet, LocalDate yearFrom,
            LocalDate yearTo, LocalDate end) throws SQLException {
        return byPerson(c, sheet, end.plusDays(1), end, true, yearFrom, yearTo);
    }

    private static Map<Long, BigDecimal> byPerson(Connection c, String sheet, LocalDate from, LocalDate to,
            boolean carried) throws SQLException {
        return byPerson(c, sheet, from, to, carried, null, null);
    }

    private static Map<Long, BigDecimal> byPerson(Connection c, String sheet, LocalDate from, LocalDate to,
            boolean carried, LocalDate homeFrom, LocalDate homeTo) throws SQLException {
        boolean home = homeFrom != null;
        Map<Long, BigDecimal> byPerson = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY " + PersonController.LIST_ORDER)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byPerson.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                }
            }
        }
        List<Rate> rates = rates(c, sheet);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        Map<Long, List<PersonController.Dated>> grades = PersonController.gradesOn(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, cl.amount, cl.claim_date, cl.due, cl.stated, cl.stated_due, cl.status, "
                        + ClaimController.ROUND_DATE + ", cl.due_by, " + STATUS_AT_END + ", " + RETIRED_SQL + ", cl.id, cl.waived FROM claim cl "
                        + "JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.sheet_id = ? AND NOT " + DEFERRED_SQL + (carried
                                ? " AND cl.due_by < ? AND cl.due_by <= ? AND EXISTS (SELECT 1 FROM period hp WHERE hp.sheet_id = cl.sheet_id "
                                        + "AND hp.from_date <= cl.due_by AND hp.to_date >= cl.due_by"
                                        + (home ? " AND hp.from_date BETWEEN ? AND ?" : "") + ")"
                                : " AND cl.due_by BETWEEN ? AND ?"))) {
            ps.setDate(1, Date.valueOf(to));
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(from));
            ps.setDate(4, Date.valueOf(to));
            if (home) {
                ps.setDate(5, Date.valueOf(homeFrom));
                ps.setDate(6, Date.valueOf(homeTo));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    // Counted by its status at the end of the period's last day, under the live rules.
                    String then = rs.getString(10);
                    if (carried && !"OPEN".equals(then) && !"PENDING".equals(then)) {
                        continue;
                    }
                    // A retirement date reached leaves out only a claim still OPEN or PENDING; one voided or settled since still counts.
                    String now = rs.getString(7);
                    boolean held = rs.getBoolean(11) && ("OPEN".equals(now) || "PENDING".equals(now));
                    boolean counts = "SETTLED".equals(then) || (("OPEN".equals(then) || "PENDING".equals(then)) && rs.getBoolean(5))
                            || (("OPEN".equals(then) || "PENDING".equals(then)) && !held);
                    if (!counts) {
                        continue;
                    }
                    BigDecimal fixed = rs.getBigDecimal(4);
                    String grade = gradeOn(grades, rs.getLong(1), rs.getDate(3).toLocalDate());
                    BigDecimal figure = fixed != null ? fixed
                            : rs.getBoolean(5) ? rs.getBigDecimal(6)
                            : liveDue(rates, grade,
                                    rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), late.rounding(rs.getDate(8).toLocalDate()),
                                    rs.getLong(12));
                    if (fixed == null && !rs.getBoolean(5)) {
                        figure = ClaimController.dueOf(figure, rs.getBigDecimal(2), ClaimController.lateStatus(rs.getString(7), rs.getBoolean(13)), rs.getDate(3).toLocalDate(),
                                late.lateFrom(grade, rs.getDate(3).toLocalDate(), rs.getDate(9).toLocalDate()),
                                rs.getDate(8).toLocalDate(), late);
                    }
                    if (figure != null) {
                        byPerson.merge(rs.getLong(1), figure, BigDecimal::add);
                    }
                }
            }
        }
        if (carried && !home) {
            // Opening balances pasted for the period add to the carried figure.
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT o.person_id, o.amount FROM period_opening o JOIN period pd ON pd.id = o.period_id "
                            + "WHERE o.sheet_id = ? AND pd.sheet_id = ? AND pd.from_date = ? AND pd.to_date = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, sheet);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (byPerson.containsKey(rs.getLong(1))) {
                            byPerson.merge(rs.getLong(1), rs.getBigDecimal(2), BigDecimal::add);
                        }
                    }
                }
            }
        }
        byPerson.replaceAll((k, v) -> v.setScale(2));
        return byPerson;
    }

    static List<Rate> rates(Connection c, String sheet) throws SQLException {
        return withAncestors(c, sheet, ownRates(c, sheet), null);
    }

    /** The sheet's own rates, each with its replaced versions. */
    static List<Rate> ownRates(Connection c, String sheet) throws SQLException {
        Map<Long, List<Version>> older = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT v.rate_id, v.pct, v.to_date, v.after_claim FROM rate_version v JOIN rate r ON r.id = v.rate_id "
                        + "WHERE r.sheet_id = ? ORDER BY v.rate_id, v.version DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(3);
                    long after = rs.getLong(4);
                    older.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Version(rs.getBigDecimal(2),
                            to == null ? null : to.toLocalDate(), rs.wasNull() ? null : after));
                }
            }
        }
        List<Rate> rates = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date, after_claim, id FROM rate WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    long after = rs.getLong(5);
                    Long afterClaim = rs.wasNull() ? null : after;
                    rates.add(new Rate(rs.getString(1), rs.getBigDecimal(2), from == null ? null : from.toLocalDate(),
                            to == null ? null : to.toLocalDate(), 0, afterClaim,
                            List.copyOf(older.getOrDefault(rs.getLong(6), List.of()))));
                }
            }
        }
        return rates;
    }

    /** The person's grade in force on the date, from grades already read. */
    private static String gradeOn(Map<Long, List<PersonController.Dated>> grades, long person, LocalDate date) {
        return PersonController.gradeOn(grades.getOrDefault(person, List.of()), date);
    }

    /** As {@link ClaimController#liveDue}, from rates already read, for the claim given. */
    private static BigDecimal liveDue(List<Rate> rates, String grade, BigDecimal amount,
            LocalDate date, java.math.RoundingMode mode, long claim) {
        return ClaimController.liveDue(pct(rates, grade, date, claim), amount, mode);
    }

    /** As {@link ClaimController#pct}, from rates already read: the rate in force, without regard to forward-only rates. */
    static BigDecimal pct(List<Rate> rates, String grade, LocalDate date) {
        return pct(rates, grade, date, null);
    }

    /**
     * The rate the claim uses ({@code claim} its id; null for the rate in force without regard to
     * forward-only rates), from rates already read: among the versions it may use (see
     * {@link Rate#seenBy}), the sheet's own in force, else its parent's, and so on up.
     */
    static BigDecimal pct(List<Rate> rates, String grade, LocalDate date, Long claim) {
        int deepest = 0;
        for (Rate r : rates) {
            deepest = Math.max(deepest, r.level);
        }
        for (int level = 0; level <= deepest; level++) {
            BigDecimal pct = pctAt(rates, grade, date, level, claim);
            if (pct != null) {
                return pct;
            }
        }
        return null;
    }

    private static BigDecimal pctAt(List<Rate> rates, String grade, LocalDate date, int level, Long claim) {
        Rate found = null;
        for (Rate each : rates) {
            if (each.level != level || !each.grade.equals(grade) || (each.from != null && each.from.isAfter(date))) {
                continue;
            }
            Rate r = each.seenBy(claim);
            if (r == null) {
                continue;
            }
            if (found == null || (r.from != null && (found.from == null || r.from.isAfter(found.from)))) {
                found = r;
            }
        }
        return found == null || (found.to != null && found.to.isBefore(date)) ? null : found.pct;
    }
}
