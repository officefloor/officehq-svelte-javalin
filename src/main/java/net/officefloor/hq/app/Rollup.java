package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The sheet's figures as the screen shows them — each person's claimed, due-total and overdue-total, and the sheet's
 * claimed-total, due-total and overdue-total — worked out in the store so a change can audit how it moved them.
 *
 * <p>A change takes {@link #of(Connection, String)} before it writes (within its transaction, which
 * locks the sheet's row so changes on one sheet are taken one at a time), writes its own audit line,
 * then calls {@link #audit(Connection, String, String)} on the snapshot before committing: one
 * {@code ROLLUP} line per person whose figures moved (people in the order they were added; a person
 * who did not exist before counts as moved), then a {@code TOTALS} line when the sheet's totals moved.
 */
public final class Rollup {

    /** One person's figures: claimed (two decimals), due-total (null when n/a) and overdue-total (two decimals); and
     *  their settled-total and open-total as the screen shows them (the due of their SETTLED, and open, claims that
     *  count, shared parts moved in and out by the claim's status). */
    record Figures(String name, BigDecimal claimed, BigDecimal dueTotal, BigDecimal overdueTotal, BigDecimal settled,
            int overdueCount, String grade, BigDecimal settledTotal, BigDecimal openTotal) {
        /** The person's score as the screen shows it: their settled figure (SETTLED claims that correct
         *  nothing) divided by 100, minus 5 for every
         *  overdue claim that counts, rounded half to even to a whole number. */
        long score() {
            return settled.movePointLeft(2).setScale(0, RoundingMode.HALF_EVEN).longValue() - 5L * overdueCount;
        }

        boolean sameAs(Figures o) {
            return o != null && claimed.compareTo(o.claimed) == 0 && Objects.equals(shown(dueTotal), shown(o.dueTotal))
                    && overdueTotal.compareTo(o.overdueTotal) == 0;
        }
    }

    /**
     * A rate of a grade; {@code level} is the sheet it is kept on: 0 the sheet itself, 1 its parent, 2 the
     * parent's parent, 3 the one above that. {@code forward} is, for a forward-only rate (saved with a from-date on or
     * after the sheet's today), the highest claim id when it was saved: it applies only to claims with a greater id;
     * null when it applies to every claim. A list of rates holds every version of a grade and from-date, oldest
     * first, so the last one that applies to a claim is the one it uses.
     */
    record Rate(String grade, BigDecimal pct, LocalDate from, LocalDate to, int level, Long forward) {
        Rate(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
            this(grade, pct, from, to, 0, null);
        }

        Rate(String grade, BigDecimal pct, LocalDate from, LocalDate to, int level) {
            this(grade, pct, from, to, level, null);
        }

        /** Whether the rate applies to claim {@code claimId}; a null claim asks for the rate in force regardless. */
        boolean appliesTo(Long claimId) {
            return forward == null || claimId == null || claimId > forward;
        }
    }

    /** How many sheets up a grade's rate is looked for when the sheet has none in force. */
    static final int PARENT_LEVELS = 3;

    /** The sheet's own rates (level 0), then those of its parent, its parent's parent and so on, up to three levels. */
    static List<Rate> rates(Connection c, String sheet) throws SQLException {
        List<Rate> rates = new ArrayList<>(ownRates(c, sheet, 0));
        rates.addAll(ancestorRates(c, sheet));
        return rates;
    }

    /**
     * The rates of the sheets of the sheet's lineage (see {@link #lineage}): its parent (level 1), its parent's
     * parent (level 2) and the one above (level 3), then for a clone its source and that sheet's lineage.
     */
    static List<Rate> ancestorRates(Connection c, String sheet) throws SQLException {
        List<Rate> rates = new ArrayList<>();
        // While an as-of view is answered, the scratch database holds only this sheet (its today the as-of date):
        // the ancestors are read from the store, each with its rates as they stood at the end of that date.
        // A preview holds the sheet's current rows, so its ancestors' current rates are read.
        LocalDate asof = Database.usingScratch() && !AsOfView.previewing() ? DatedSettings.of(c, sheet).today() : null;
        try (Connection store = Database.usingScratch() ? Database.store().getConnection() : null) {
            Connection src = store != null ? store : c;
            List<String> chain = lineage(src, sheet);
            for (int i = 0; i < chain.size(); i++) {
                rates.addAll(asof != null ? AsOf.rates(src, chain.get(i), asof, i + 1) : ownRates(src, chain.get(i), i + 1));
            }
        }
        return rates;
    }

    /** The sheet's ancestors, nearest first, up to three, as named now (the parent is not dated) in {@code src}, the store. */
    static List<String> ancestors(Connection src, String sheet) throws SQLException {
        List<String> chain = new ArrayList<>();
        String at = parentOf(src, sheet);
        while (at != null && chain.size() < PARENT_LEVELS && !at.equals(sheet) && !chain.contains(at)) {
            chain.add(at);
            at = parentOf(src, at);
        }
        return chain;
    }

    /**
     * The sheets whose rates the sheet takes, in order, for a grade with none in force on a date: its ancestors (see
     * {@link #ancestors}); then, for a clone, the sheet it was cloned from, followed by that sheet's own lineage (its
     * ancestors, then its source, and so on). Each sheet appears once; the sheet itself never.
     */
    static List<String> lineage(Connection src, String sheet) throws SQLException {
        List<String> chain = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(sheet);
        for (String at = sheet; at != null; ) {
            for (String a : ancestors(src, at)) {
                if (seen.add(a)) {
                    chain.add(a);
                }
            }
            String source = sourceOf(src, at);
            if (source == null || !seen.add(source)) {
                break;
            }
            chain.add(source);
            at = source;
        }
        return chain;
    }

    /** The sheet a clone was copied from; null when the sheet is not a clone. */
    static String sourceOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's parent sheet id; null when it names none. */
    static String parentOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static List<Rate> ownRates(Connection c, String sheet, int level) throws SQLException {
        List<Rate> rates = new ArrayList<>();
        // every version, the one in force (in rate) last for its grade and from-date
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date, forward_after, from_key, version FROM rate WHERE sheet_id = ?"
                        + " UNION ALL SELECT grade, pct, from_date, to_date, forward_after, from_key, version FROM rate_version WHERE sheet_id = ?"
                        + " ORDER BY 1, 6, 7")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date f = rs.getDate(3);
                    Long forward = rs.getObject(5) == null ? null : rs.getLong(5);
                    rates.add(new Rate(rs.getString(1), rs.getBigDecimal(2), f == null ? null : f.toLocalDate(),
                            rs.getDate(4) == null ? null : rs.getDate(4).toLocalDate(), level, forward));
                }
            }
        }
        return rates;
    }

    private record ClaimRow(long personId, BigDecimal amount, LocalDate date, String status, BigDecimal settledDue,
            boolean stated, BigDecimal statedDue, LocalDate roundDate, LocalDate dueBy, boolean deferred, boolean correction,
            Long id) {
        /** {@code correction}: the claim corrects another, so it counts in no one's claimed (its due still counts). */
        ClaimRow(long personId, BigDecimal amount, LocalDate date, String status, BigDecimal settledDue,
                boolean stated, BigDecimal statedDue, LocalDate roundDate, LocalDate dueBy, boolean deferred, long id) {
            this(personId, amount, date, status, settledDue, stated, statedDue, roundDate, dueBy, deferred, false, id);
        }

        /** Whether the claim counts in a live total: a deferred claim does not, nor does an OPEN claim dated
         *  within one of its person's holds, unless a statement binds it. */
        boolean countsLive(Holds holds) {
            return !deferred && Rollup.countsLive(status, stated, date, holds);
        }
    }

    /**
     * The SQL column (over claim {@code c}) of whether a claim is deferred now: deferred until a date the sheet's
     * today has not reached, and not bound by a statement. A deferred claim counts in no total, is not overdue and
     * cannot be settled. While a statement binds the claim its deferral waits: it stays in the totals and counts and
     * can be settled; the deferral takes effect once the binding ends (even on a claim settled while bound).
     */
    static final String DEFERRED = "(NOT c.stated AND c.deferred_until IS NOT NULL"
            + " AND c.deferred_until > (SELECT s.today FROM sheet s WHERE s.id = c.sheet_id))";

    /** Whether a status counts as open: OPEN, or PENDING (settled by a clerk above the limit, awaiting a steward). */
    static boolean isOpen(String status) {
        return status.equals("OPEN") || status.equals("PENDING");
    }

    /** Whether a claim counts in a live total: SETTLED, or open and either bound by a statement or dated
     *  outside every one of its person's holds. */
    static boolean countsLive(String status, boolean stated, LocalDate date, Holds holds) {
        return status.equals("SETTLED") || (isOpen(status) && (boundBy(status, stated) || !holds.covers(date)));
    }

    /** Whether a claim of {@code status} is bound by a statement that included it: any claim that counted when it
     *  was taken, a PENDING one included. */
    static boolean boundBy(String status, boolean stated) {
        return stated;
    }

    private final Map<Long, Figures> before;

    private Rollup(Map<Long, Figures> before) {
        this.before = before;
    }

    /** The sheet's figures before a change; locks the sheet's row for the rest of the transaction. */
    public static Rollup of(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
        return new Rollup(figures(c, sheet));
    }

    /**
     * Audit one {@code SNAPSHOT} line per person (in list order) with their due-total as it stood in this
     * snapshot, taken before the change: written when the sheet's today changes, for the day being left,
     * and kept as each person's snapshot line ({@code dayLeft} null: the sheet had no today, none is kept).
     */
    public void snapshot(Connection c, String sheet, String user, LocalDate dayLeft) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_snapshot (person_id, snapshot_day, due_total) VALUES (?, ?, ?)")) {
            for (Map.Entry<Long, Figures> e : dayLeft == null ? Map.<Long, Figures>of().entrySet() : before.entrySet()) {
                ps.setLong(1, e.getKey());
                ps.setDate(2, Date.valueOf(dayLeft));
                ps.setBigDecimal(3, e.getValue().dueTotal());
                ps.executeUpdate();
            }
        }
        if (SettingsController.scoreLog(c, sheet)) {
            for (Figures f : before.values()) {
                Audit.record("SCORE sheet=" + sheet + " by=" + user + " name=" + f.name() + " score=" + f.score());
            }
        }
        for (Figures f : before.values()) {
            Audit.record("SNAPSHOT sheet=" + sheet + " by=" + user + " name=" + f.name() + " due-total=" + shown(f.dueTotal()));
        }
    }

    /** Audit how the change moved the sheet's figures since this snapshot; nothing when none moved. */
    public void audit(Connection c, String sheet, String user) throws SQLException {
        Map<Long, Figures> after = figures(c, sheet);
        String prefix = " sheet=" + sheet + " by=" + user;
        for (Map.Entry<Long, Figures> e : after.entrySet()) {
            Figures now = e.getValue();
            if (!now.sameAs(before.get(e.getKey()))) {
                Audit.record("ROLLUP" + prefix + " person=" + now.name() + " claimed=" + ClaimController.money(now.claimed())
                        + " due-total=" + shown(now.dueTotal()) + " overdue-total=" + ClaimController.money(now.overdueTotal()));
            }
        }
        BigDecimal claimedBefore = claimedTotal(before);
        BigDecimal dueBefore = dueTotal(before);
        BigDecimal claimedAfter = claimedTotal(after);
        BigDecimal dueAfter = dueTotal(after);
        BigDecimal overdueBefore = overdueTotal(before);
        BigDecimal overdueAfter = overdueTotal(after);
        if (claimedBefore.compareTo(claimedAfter) != 0 || dueBefore.compareTo(dueAfter) != 0
                || overdueBefore.compareTo(overdueAfter) != 0) {
            Audit.record("TOTALS" + prefix + " claimed-total=" + ClaimController.money(claimedAfter)
                    + " due-total=" + ClaimController.money(dueAfter) + " overdue-total=" + ClaimController.money(overdueAfter));
        }
        alerts(c, sheet, prefix, before, after);
    }

    /**
     * Audit one {@code ALERT} line (in list order) for each person whose due-total went from at or below the sheet's
     * alert threshold (or none) to above it; nothing when the threshold is off.
     */
    private static void alerts(Connection c, String sheet, String prefix, Map<Long, Figures> before, Map<Long, Figures> after)
            throws SQLException {
        BigDecimal threshold = alertThreshold(c, sheet);
        if (threshold == null) {
            return;
        }
        for (Map.Entry<Long, Figures> e : after.entrySet()) {
            Figures now = e.getValue();
            Figures was = before.get(e.getKey());
            boolean above = now.dueTotal() != null && now.dueTotal().compareTo(threshold) > 0;
            boolean wasAbove = was != null && was.dueTotal() != null && was.dueTotal().compareTo(threshold) > 0;
            if (above && !wasAbove) {
                Audit.record("ALERT" + prefix + " name=" + now.name() + " due-total=" + shown(now.dueTotal()));
            }
        }
    }

    /** The sheet's alert threshold (two decimals); null when it is off. */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** Audit one {@code ROLLUP} line for every person on the sheet (in the order they were added), then its {@code TOTALS}. */
    public static void auditAll(Connection c, String sheet, String user) throws SQLException {
        Map<Long, Figures> all = figures(c, sheet);
        String prefix = " sheet=" + sheet + " by=" + user;
        for (Figures now : all.values()) {
            Audit.record("ROLLUP" + prefix + " person=" + now.name() + " claimed=" + ClaimController.money(now.claimed())
                    + " due-total=" + shown(now.dueTotal()) + " overdue-total=" + ClaimController.money(now.overdueTotal()));
        }
        Audit.record("TOTALS" + prefix + " claimed-total=" + ClaimController.money(claimedTotal(all))
                + " due-total=" + ClaimController.money(dueTotal(all)) + " overdue-total=" + ClaimController.money(overdueTotal(all)));
        alerts(c, sheet, prefix, Map.of(), all);
    }

    private static BigDecimal claimedTotal(Map<Long, Figures> figures) {
        return figures.values().stream().map(Figures::claimed).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }

    /** The sheet's overdue-total: everyone's overdue-total added up, trimmed as for {@link #trimmedSum}. */
    private static BigDecimal overdueTotal(Map<Long, Figures> figures) {
        return trimmedSum(figures.values().stream().map(Figures::overdueTotal).toList());
    }

    /** The sheet's due-total: everyone's due-total added up, skipping those that are n/a, trimmed as for {@link #trimmedSum}. */
    private static BigDecimal dueTotal(Map<Long, Figures> figures) {
        return trimmedSum(figures.values().stream().map(Figures::dueTotal).filter(Objects::nonNull).toList());
    }

    /** The figures added up, leaving out the single highest and the single lowest when there are three or more. */
    static BigDecimal trimmedSum(java.util.List<BigDecimal> values) {
        BigDecimal sum = values.stream().reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
        if (values.size() < 3) return sum;
        BigDecimal max = values.stream().max(BigDecimal::compareTo).orElseThrow();
        BigDecimal min = values.stream().min(BigDecimal::compareTo).orElseThrow();
        return sum.subtract(max).subtract(min);
    }

    private static String shown(BigDecimal d) {
        return StatementController.shown(d);
    }

    /** A sheet's figures as its header shows them: how many people, its due-total and its overdue-total. */
    record SheetTotals(int people, BigDecimal dueTotal, BigDecimal overdueTotal) {
    }

    /** The sheet's figures as its screen shows them now, read on {@code c}. */
    static SheetTotals totals(Connection c, String sheet) throws SQLException {
        Map<Long, Figures> figures = figures(c, sheet);
        return new SheetTotals(figures.size(), dueTotal(figures), overdueTotal(figures));
    }

    /** A sheet's figures per grade and per status: due-totals of the people on each grade, and claims in each status. */
    record Breakdown(Map<String, BigDecimal> gradeDue, Map<String, Integer> statusCount) {
    }

    static final List<String> GRADES = GradeController.BUILT_IN;
    static final List<String> STATUSES = List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /**
     * The sheet's figures as its summary shows them: per grade, the due-totals (n/a skipped) of the people on it on
     * the sheet's today, retired people left out; per status, how many of its claims are in it.
     */
    static Breakdown breakdown(Connection c, String sheet) throws SQLException {
        Map<Long, Figures> figures = figures(c, sheet);
        LocalDate today = DatedSettings.of(c, sheet).today();
        Map<Long, Grades> grades = Grades.ofSheet(c, sheet);
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        for (String g : GradeController.of(sheet)) gradeDue.put(g, BigDecimal.ZERO.setScale(2));
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, grade, retired_from FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    if (rs.getDate(3) != null) continue;
                    String on = grades.getOrDefault(id, new Grades(rs.getString(2), List.of())).on(today);
                    Figures f = figures.get(id);
                    if (on == null || !gradeDue.containsKey(on) || f == null || f.dueTotal() == null) continue;
                    gradeDue.merge(on, f.dueTotal(), BigDecimal::add);
                }
            }
        }
        Map<String, Integer> statusCount = new LinkedHashMap<>();
        for (String st : STATUSES) statusCount.put(st, 0);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, COUNT(*) FROM claim WHERE sheet_id = ? GROUP BY status")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int count = rs.getInt(2);
                    statusCount.computeIfPresent(rs.getString(1), (k, v) -> v + count);
                }
            }
        }
        return new Breakdown(gradeDue, statusCount);
    }

    /** The sheet's children: the sheets naming it as their parent, in id order. */
    static List<String> childrenOf(Connection c, String sheet) throws SQLException {
        List<String> children = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    children.add(rs.getString(1));
                }
            }
        }
        return children;
    }

    /** The sheet's descendants (its children, their children and so on, at any depth), each once; never the sheet itself. */
    static List<String> descendants(Connection c, String sheet) throws SQLException {
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        while (!todo.isEmpty()) {
            for (String child : childrenOf(c, todo.poll())) {
                if (!child.equals(sheet) && seen.add(child)) {
                    todo.add(child);
                }
            }
        }
        return new ArrayList<>(seen);
    }

    /** Every person's figures on the sheet, in the order they were added. */
    static Map<Long, Figures> figures(Connection c, String sheet) throws SQLException {
        return figures(c, sheet, new HashMap<>());
    }

    /**
     * What shared claims move into (positive) or out of (negative) each person's due-total, by person id: the parts
     * they hold of others' claims, less the parts others hold of theirs; a person with no share is absent.
     */
    static Map<Long, BigDecimal> shareMoves(Connection c, String sheet) throws SQLException {
        Map<Long, BigDecimal> moves = new HashMap<>();
        figures(c, sheet, moves);
        return moves;
    }

    private static Map<Long, Figures> figures(Connection c, String sheet, Map<Long, BigDecimal> moves) throws SQLException {
        DatedSettings dated = DatedSettings.of(c, sheet);
        LocalDate today = dated.today();
        Late late = Late.of(c, sheet, today, dated);
        Policy policy = Policy.of(c, sheet);
        List<Rate> rates = rates(c, sheet);
        Map<Long, List<ClaimRow>> claims = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.status, c.settled_due, c.stated, c.stated_due, " + ROUND_DATE
                        + ", c.due_by, " + DEFERRED + ", c.corrects IS NOT NULL, c.id FROM claim c WHERE c.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimRow r = new ClaimRow(rs.getLong(1), rs.getBigDecimal(2), rs.getDate(3).toLocalDate(),
                            rs.getString(4), rs.getBigDecimal(5), rs.getBoolean(6), rs.getBigDecimal(7), rs.getDate(8).toLocalDate(), rs.getDate(9).toLocalDate(), rs.getBoolean(10), rs.getBoolean(11), rs.getLong(12));
                    claims.computeIfAbsent(r.personId(), k -> new ArrayList<>()).add(r);
                }
            }
        }
        Map<Long, Grades> grades = Grades.ofSheet(c, sheet);
        Map<Long, Holds> holds = Holds.liveOfSheet(c, sheet);
        Map<Long, Map<Long, BigDecimal>> shares = ClaimShareController.ofSheet(c, sheet);
        // each person's figures before the cap, then the parts of shared claims they hold
        record Raw(String name, BigDecimal claimed, BigDecimal due, BigDecimal overdue, BigDecimal settled, int overdueCount,
                boolean shown, String grade, BigDecimal settledTotal, BigDecimal openTotal, BigDecimal cap) {
        }
        Map<Long, Raw> raw = new LinkedHashMap<>();
        Map<Long, BigDecimal> heldParts = new HashMap<>();
        // the parts held of others' claims, by the claim's status: SETTLED, or any other (open)
        Map<Long, BigDecimal> heldSettled = new HashMap<>();
        Map<Long, BigDecimal> heldOpen = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, retired_from FROM person WHERE sheet_id = ? ORDER BY list_position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    Grades grade = grades.getOrDefault(id, new Grades(rs.getString(3), List.of()));
                    // a hold takes a claim out of no total; only the person's retirement does
                    Holds held = holds.getOrDefault(id, Holds.NONE);
                    Holds retired = Holds.NONE.live(rs.getDate(4) == null ? null : rs.getDate(4).toLocalDate(), today);
                    BigDecimal claimed = BigDecimal.ZERO.setScale(2);
                    BigDecimal due = BigDecimal.ZERO.setScale(2);
                    BigDecimal overdue = BigDecimal.ZERO.setScale(2);
                    BigDecimal settled = BigDecimal.ZERO.setScale(2);
                    BigDecimal settledTotal = BigDecimal.ZERO.setScale(2);
                    BigDecimal openTotal = BigDecimal.ZERO.setScale(2);
                    int overdueCount = 0;
                    boolean kept = false;
                    LocalDate latest = null;
                    for (ClaimRow r : claims.getOrDefault(id, List.of())) {
                        if (!r.correction() && r.countsLive(retired)) {
                            claimed = claimed.add(r.amount());
                        }
                        if (!r.countsLive(held)) {
                            continue;
                        }
                        if (latest == null || r.date().isAfter(latest)) {
                            latest = r.date();
                        }
                        if (late.overdue(r.status(), r.dueBy(), r.date(), grade.on(r.date()))) {
                            overdueCount++;
                        }
                        RoundingMode mode = policy.mode(r.roundDate());
                        BigDecimal figure = r.settledDue() != null ? r.settledDue()
                                : boundBy(r.status(), r.stated()) ? r.statedDue()
                                : dueOn(rates, grade.on(r.date()), r.date(), r.amount(), mode, r.id());
                        if (figure != null) {
                            // a claim priced at a grade in force on its own date has a figure too
                            kept = true;
                            BigDecimal shownDue = r.settledDue() != null || boundBy(r.status(), r.stated()) ? figure
                                    : late.liveDue(r.id(), figure, r.amount(), dated.floorOn(r.date()), r.status(), r.dueBy(), r.date(), grade.on(r.date()), mode);
                            due = due.add(shownDue);
                            boolean settledClaim = r.status().equals("SETTLED");
                            if (settledClaim) {
                                settledTotal = settledTotal.add(shownDue);
                            } else if (isOpen(r.status())) {
                                openTotal = openTotal.add(shownDue);
                            }
                            // a shared claim's holders each take their part (at their own grade's rate; a settled
                            // claim's parts frozen with its due); its own person the rest
                            for (Map.Entry<Long, BigDecimal> sh : shares.getOrDefault(r.id(), Map.of()).entrySet()) {
                                Grades holderGrade = grades.get(sh.getKey());
                                BigDecimal part = r.settledDue() != null ? ClaimShareController.part(shownDue, sh.getValue())
                                        : ClaimShareController.part(rates, holderGrade == null ? null : holderGrade.on(r.date()),
                                                r.date(), r.amount(), sh.getValue(), mode, r.id());
                                if (part == null) {
                                    // the holder's grade has no rate on the claim's date: their part is 0.00
                                    continue;
                                }
                                due = due.subtract(part);
                                if (settledClaim) {
                                    settledTotal = settledTotal.subtract(part);
                                } else {
                                    openTotal = openTotal.subtract(part);
                                }
                                heldParts.merge(sh.getKey(), part, BigDecimal::add);
                                (settledClaim ? heldSettled : heldOpen).merge(sh.getKey(), part, BigDecimal::add);
                                moves.merge(id, part.negate(), BigDecimal::add);
                                moves.merge(sh.getKey(), part, BigDecimal::add);
                            }
                            // the score's settled figure leaves out corrections
                            if (r.status().equals("SETTLED") && !r.correction()) {
                                settled = settled.add(shownDue);
                            }
                            // overdue: an open claim whose due-by (plus its grade's grace) is before today
                            if (late.overdue(r.status(), r.dueBy(), r.date(), grade.on(r.date()))) {
                                overdue = overdue.add(shownDue);
                            }
                        }
                    }
                    boolean rateToday = today != null && rateOn(rates, grade.on(today), today) != null;
                    raw.put(id, new Raw(rs.getString(2), claimed, due, overdue, settled, overdueCount, rateToday || kept, grade.on(today), settledTotal, openTotal,
                            capOn(dated, latest)));
                }
            }
        }
        Map<Long, BigDecimal> cutTotals = PoolCuts.personTotals(c, sheet);
        Map<Long, Figures> figures = new LinkedHashMap<>();
        for (Map.Entry<Long, Raw> e : raw.entrySet()) {
            Raw f = e.getValue();
            BigDecimal part = heldParts.get(e.getKey());
            BigDecimal due = part == null ? f.due() : f.due().add(part);
            figures.put(e.getKey(), new Figures(f.name(), f.claimed(), f.shown() || part != null ? capped(due, lessCut(f.cap(), cutTotals.get(e.getKey()))) : null,
                    f.overdue(), f.settled(), f.overdueCount(), f.grade(),
                    f.settledTotal().add(heldSettled.getOrDefault(e.getKey(), BigDecimal.ZERO)),
                    f.openTotal().add(heldOpen.getOrDefault(e.getKey(), BigDecimal.ZERO))));
        }
        return figures;
    }

    /**
     * The due-total of the claims due by from {@code from} to {@code to} (inclusive) that counted at the end of
     * {@code to} by the status their log records then (an OPEN claim within its person's hold does not, unless bound;
     * nor does a claim deferred now): each claim's figure (settled, else stated, else live at its person's grade rate on its date, at least the floor) added up.
     */
    static BigDecimal periodDue(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        return periodDueByPerson(c, sheet, from, to).values().stream().reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }

    /**
     * Every person's due-total for the claims due by from {@code from} to {@code to} (inclusive), as for
     * {@link #periodDue}: one entry per person on the sheet, in the order they were added (0.00 when none counts).
     */
    static Map<Long, BigDecimal> periodDueByPerson(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        return periodFigures(c, sheet, from, to, false);
    }

    /**
     * Every person's carried figure for the period from {@code from} to {@code to}: the figures (as for
     * {@link #periodDue}) of their claims that belong to a period of the sheet ending before {@code from}, that
     * counted at the end of {@code to} and were then still OPEN or PENDING by their status log. One entry per
     * person on the sheet, in the order they were added (0.00 when none is carried).
     */
    static Map<Long, BigDecimal> periodCarriedByPerson(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        Map<Long, BigDecimal> carried = periodFigures(c, sheet, from, to, true);
        // the period's opening balances are carried into it too
        for (Map.Entry<Long, BigDecimal> e : OpeningController.ofPeriod(c, sheet, from, to).entrySet()) {
            carried.computeIfPresent(e.getKey(), (k, v) -> v.add(e.getValue()));
        }
        return carried;
    }

    /**
     * Every person's open figure at the end of {@code end}: the figures (as for {@link #periodDue}) of their claims
     * due by a date in a period of the sheet starting from {@code yearFrom} to {@code yearTo} (a fiscal year's
     * periods), that counted at the end of {@code end} and were then still OPEN or PENDING by their status log.
     * One entry per person on the sheet, in the order they were added (0.00 when none is open).
     */
    static Map<Long, BigDecimal> yearEndOpenByPerson(Connection c, String sheet, LocalDate yearFrom, LocalDate yearTo,
            LocalDate end) throws SQLException {
        return periodFigures(c, sheet, yearFrom, end, true, yearTo);
    }

    private static Map<Long, BigDecimal> periodFigures(Connection c, String sheet, LocalDate from, LocalDate to, boolean carried)
            throws SQLException {
        return periodFigures(c, sheet, from, to, carried, null);
    }

    /**
     * As {@link #periodDueByPerson} ({@code carried} false) or {@link #periodCarriedByPerson} ({@code carried} true);
     * given a {@code yearTo}, the carried claims are instead those in a period starting from {@code from} to
     * {@code yearTo}, taken at the end of {@code to}.
     */
    private static Map<Long, BigDecimal> periodFigures(Connection c, String sheet, LocalDate from, LocalDate to, boolean carried,
            LocalDate yearTo) throws SQLException {
        List<Rate> rates = rates(c, sheet);
        DatedSettings dated = DatedSettings.of(c, sheet);
        Late late = Late.of(c, sheet, dated.today(), dated);
        Policy policy = Policy.of(c, sheet);
        Map<Long, Grades> grades = Grades.ofSheet(c, sheet);
        Map<Long, Holds> holds = Holds.liveOfSheet(c, sheet);
        Map<Long, List<ClaimLog.Entry>> logs = ClaimLog.ofSheet(c, sheet);
        Map<Long, BigDecimal> due = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY list_position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.amount, c.claim_date, c.status, c.settled_due, c.stated, c.stated_due, p.id, " + ROUND_DATE + ", c.due_by, " + DEFERRED + ", c.id, c.held FROM claim c "
                        + "JOIN person p ON p.id = c.person_id WHERE c.sheet_id = ? AND "
                        + (yearTo != null
                                ? "EXISTS (SELECT 1 FROM period q WHERE q.sheet_id = c.sheet_id AND c.due_by >= q.from_date"
                                        + " AND c.due_by <= q.to_date AND q.from_date >= ? AND q.from_date <= ?)"
                                : carried
                                ? "EXISTS (SELECT 1 FROM period q WHERE q.sheet_id = c.sheet_id AND c.due_by >= q.from_date"
                                        + " AND c.due_by <= q.to_date AND q.to_date < ?)"
                                : "c.due_by >= ? AND c.due_by <= ?"))) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            if (yearTo != null) {
                ps.setDate(3, Date.valueOf(yearTo));
            } else if (!carried) {
                ps.setDate(3, Date.valueOf(to));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimRow r = new ClaimRow(0, rs.getBigDecimal(1), rs.getDate(2).toLocalDate(), rs.getString(3),
                            rs.getBigDecimal(4), rs.getBoolean(5), rs.getBigDecimal(6), rs.getDate(8).toLocalDate(), rs.getDate(9).toLocalDate(), rs.getBoolean(10), rs.getLong(11));
                    String then = statusAt(logs.getOrDefault(rs.getLong(11), List.of()), r.status(), to);
                    // A retirement keeps out only a claim still open now: one since settled or voided counts by its status then.
                    Holds held = !isOpen(r.status()) ? Holds.NONE : holds.getOrDefault(rs.getLong(7), Holds.NONE);
                    if (then == null || r.deferred() || !countsLive(then, r.stated(), r.date(), held) || (carried && !isOpen(then))) {
                        continue;
                    }
                    RoundingMode mode = policy.mode(r.roundDate());
                    BigDecimal figure = r.settledDue() != null ? r.settledDue()
                            : boundBy(r.status(), r.stated()) ? r.statedDue()
                            : dueOn(rates, grades.get(rs.getLong(7)).on(r.date()), r.date(), r.amount(), mode, r.id());
                    if (figure != null) {
                        BigDecimal shown = r.settledDue() != null || boundBy(r.status(), r.stated()) ? figure
                                : late.liveDue(r.id(), figure, r.amount(), dated.floorOn(r.date()), r.status(), r.dueBy(), r.date(),
                                        grades.get(rs.getLong(7)).on(r.date()), mode);
                        due.merge(rs.getLong(7), shown, BigDecimal::add);
                    }
                }
            }
        }
        return due;
    }

    /** A rate preview's result: how many claims would show a different due, and the sum of the differences. */
    record Preview(int count, BigDecimal diff) {
    }

    /**
     * How the sheet's OPEN and PENDING claims of people on {@code grade} (the grade in force on each claim's date)
     * would move if {@code pct} were that grade's rate on every date: how many would show a different due, and the
     * sum of new due minus current due (a due that is n/a counts as 0.00). A claim bound by a statement does not
     * change; a settled claim is not counted. Reads only.
     */
    static Preview preview(Connection c, String sheet, String grade, BigDecimal pct) throws SQLException {
        List<Rate> rates = rates(c, sheet);
        List<Rate> candidate = new ArrayList<>(rates.stream().filter(r -> !r.grade().equals(grade)).toList());
        candidate.add(new Rate(grade, pct, null, null));
        DatedSettings dated = DatedSettings.of(c, sheet);
        Late late = Late.of(c, sheet, dated.today(), dated);
        Policy policy = Policy.of(c, sheet);
        Map<Long, Grades> grades = Grades.ofSheet(c, sheet);
        int count = 0;
        BigDecimal diff = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.status, c.settled_due, c.stated, c.stated_due, " + ROUND_DATE
                        + ", c.due_by, " + DEFERRED + ", p.grade, c.id FROM claim c JOIN person p ON p.id = c.person_id"
                        + " WHERE c.sheet_id = ? AND c.status IN ('OPEN', 'PENDING') ORDER BY c.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimRow r = new ClaimRow(rs.getLong(1), rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                            rs.getBigDecimal(5), rs.getBoolean(6), rs.getBigDecimal(7), rs.getDate(8).toLocalDate(),
                            rs.getDate(9).toLocalDate(), rs.getBoolean(10), rs.getLong(12));
                    String on = grades.getOrDefault(r.personId(), new Grades(rs.getString(11), List.of())).on(r.date());
                    if (!on.equals(grade) || r.settledDue() != null || boundBy(r.status(), r.stated())) {
                        continue;
                    }
                    RoundingMode mode = policy.mode(r.roundDate());
                    BigDecimal floor = dated.floorOn(r.date());
                    // now: the due the claim shows (a forward-only rate saved after it was added leaves it be); then: the
                    // candidate on every date, for every claim
                    BigDecimal now = liveDue(late, r, dueOn(rates, on, r.date(), r.amount(), mode, r.id()), floor, on, mode);
                    BigDecimal then = liveDue(late, r, dueOn(candidate, on, r.date(), r.amount(), mode, r.id()), floor, on, mode);
                    if (Objects.equals(now, then) || (now != null && then != null && now.compareTo(then) == 0)) {
                        continue;
                    }
                    count++;
                    diff = diff.add(then == null ? BigDecimal.ZERO : then).subtract(now == null ? BigDecimal.ZERO : now);
                }
            }
        }
        return new Preview(count, diff.setScale(2));
    }

    /** A live claim's due from its rate figure, as {@link #claimDue} works it out: a deferred claim takes no late charge. */
    private static BigDecimal liveDue(Late late, ClaimRow r, BigDecimal figure, BigDecimal floor, String grade, RoundingMode mode) {
        if (figure == null) {
            return null;
        }
        return r.deferred() ? floored(r.amount(), figure, floor)
                : late.liveDue(r.id(), figure, r.amount(), floor, r.status(), r.dueBy(), r.date(), grade, mode);
    }

    /**
     * The status a claim had at the end of {@code day}, as its status log (oldest first) records it; null when it
     * was not yet added then. A claim with no log is taken at its {@code current} status.
     */
    static String statusAt(List<ClaimLog.Entry> log, String current, LocalDate day) {
        if (log.isEmpty()) {
            return current;
        }
        String status = null;
        for (ClaimLog.Entry e : log) {
            if (!LocalDate.parse(e.date()).isAfter(day)) {
                status = e.status();
            }
        }
        return status;
    }

    /**
     * One claim's due as the screen shows it now: the one fixed when it was settled, else the figure its
     * person's last statement bound it to, else live at the rate of its person's
     * grade in force on its date (at least the floor) — with its late charge on top; null (n/a) when it has no figure.
     */
    static BigDecimal claimDue(Connection c, String sheet, long claimId) throws SQLException {
        ClaimRow r;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.status, c.settled_due, c.stated, c.stated_due, " + ROUND_DATE
                        + ", c.due_by, " + DEFERRED + " FROM claim c WHERE c.id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                r = new ClaimRow(rs.getLong(1), rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                        rs.getBigDecimal(5), rs.getBoolean(6), rs.getBigDecimal(7), rs.getDate(8).toLocalDate(), rs.getDate(9).toLocalDate(), rs.getBoolean(10), claimId);
            }
        }
        RoundingMode mode = Policy.of(c, sheet).mode(r.roundDate());
        String grade = Grades.of(c, r.personId(), sheet).on(r.date());
        BigDecimal figure;
        if (r.settledDue() != null) {
            figure = r.settledDue();
        } else if (boundBy(r.status(), r.stated())) {
            figure = r.statedDue();
        } else {
            List<Rate> rates = rates(c, sheet);
            figure = dueOn(rates, grade, r.date(), r.amount(), mode, claimId);
        }
        // a settled figure, and a bound one (the due as shown when the statement was taken), stand as they are
        if (r.settledDue() != null || boundBy(r.status(), r.stated()) || figure == null) {
            return figure;
        }
        BigDecimal floor = floor(c, sheet, r.date());
        // a deferred claim is not overdue: it gathers no late charge while deferred; the floor still applies last
        return r.deferred() ? floored(r.amount(), figure, floor)
                : Late.of(c, sheet).liveDue(claimId, figure, r.amount(), floor, r.status(), r.dueBy(), r.date(), grade, mode);
    }

    /** The grade's rate in force on the date, without regard to any rate being forward-only. */
    static BigDecimal rateOn(List<Rate> rates, String grade, LocalDate date) {
        return rateOn(rates, grade, date, (Long) null);
    }

    /**
     * The grade's rate on the date for claim {@code claimId}: as in force, leaving out the forward-only rates saved
     * after the claim was added (null: the rate in force, leaving none out).
     */
    static BigDecimal rateOn(List<Rate> rates, String grade, LocalDate date, Long claimId) {
        // The sheet's own rate in force on the date; when it has none, its parent's, then the parent's parent ...,
        // then (for a clone) its source's and so on up the lineage (see lineage)
        int deepest = 0;
        for (Rate r : rates) {
            deepest = Math.max(deepest, r.level());
        }
        for (int level = 0; level <= deepest; level++) {
            BigDecimal pct = rateOn(rates, grade, date, level, claimId);
            if (pct != null) {
                return pct;
            }
        }
        return null;
    }

    /** The rate of one level in force on the date: the one whose from-date is the latest on or before it; none when that one ended before it. */
    private static BigDecimal rateOn(List<Rate> rates, String grade, LocalDate date, int level, Long claimId) {
        Rate found = null;
        for (Rate r : rates) {
            if (r.level() == level && r.grade().equals(grade) && (r.from() == null || !r.from().isAfter(date))
                    && r.appliesTo(claimId)) {
                found = r;
            }
        }
        return found == null || (found.to() != null && found.to().isBefore(date)) ? null : found.pct();
    }

    /** The rate figure on {@code amount}: amount x rate / 100, rounded by {@code mode}; no floor; null when no rate applies. */
    static BigDecimal dueOn(List<Rate> rates, String grade, LocalDate date, BigDecimal amount, RoundingMode mode, Long claimId) {
        BigDecimal pct = rateOn(rates, grade, date, claimId);
        return pct == null ? null : amount.multiply(pct).movePointLeft(2).setScale(2, mode);
    }

    /** A live due raised to the sheet's floor when below it; a correction's (a negative amount's) due has no floor. */
    static BigDecimal floored(BigDecimal amount, BigDecimal due, BigDecimal floor) {
        if (amount.signum() < 0) {
            return due;
        }
        return floor != null && due.compareTo(floor) < 0 ? floor.setScale(2) : due;
    }

    /** The sheet's cap in force on its today: the most a person's due-total can be; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        return DatedSettings.of(c, sheet).capToday();
    }

    /** The cap a person's due-total is held to: the cap less their cut total, not below 0.00; null for no cap. */
    static BigDecimal lessCut(BigDecimal cap, BigDecimal cutTotal) {
        if (cap == null || cutTotal == null) {
            return cap;
        }
        BigDecimal left = cap.subtract(cutTotal);
        return left.signum() < 0 ? BigDecimal.ZERO.setScale(2) : left;
    }

    /**
     * A person's cap: the one in force on the date of their latest claim that counts ({@code latest}); with none
     * counting, the one in force on the sheet's today. Null for none.
     */
    static BigDecimal capOn(DatedSettings dated, LocalDate latest) {
        return dated.capOn(latest != null ? latest : dated.today());
    }

    /** A person's cap ({@link #capOn}, {@code latest} the date of their latest claim that counts) held for them: less their cut total now; null when there is none. */
    static BigDecimal capFor(Connection c, String sheet, long personId, LocalDate latest) throws SQLException {
        BigDecimal cap = capOn(DatedSettings.of(c, sheet), latest);
        return cap == null ? null : lessCut(cap, PoolCuts.personTotals(c, sheet).get(personId));
    }

    /** A person's due-total held to the cap: the cap when above it; n/a (null) is not capped. */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap) {
        return dueTotal != null && cap != null && dueTotal.compareTo(cap) > 0 ? cap.setScale(2) : dueTotal;
    }

    /** The sheet's floor in force on {@code date}: the least a claim of that date's live due can be. */
    static BigDecimal floor(Connection c, String sheet, LocalDate date) throws SQLException {
        return DatedSettings.of(c, sheet).floorOn(date);
    }

    /**
     * The sheet's late charge: an OPEN claim whose due-by (fixed when it was created) is before today
     * gains, for every full 30 days it is overdue, the late percent in force on that boundary date (its due-by
     * plus 30, 60, 90 ... days) of its figure plus the charges of the boundaries before it (compounding), each rounded to two decimals by the claim's rounding (see
     * {@link Policy}), the charges added up. The charge follows the sheet's today; a statement never binds it, settling freezes it.
     */
    record Late(LocalDate today, DatedSettings settings, java.util.Set<Long> waived) {
        /** The late charge by {@code today} with no claim waived. */
        Late(LocalDate today, DatedSettings settings) {
            this(today, settings, java.util.Set.of());
        }

        static Late of(Connection c, String sheet) throws SQLException {
            DatedSettings settings = DatedSettings.of(c, sheet);
            return of(c, sheet, settings.today(), settings);
        }

        /** The sheet's late charge by {@code today}, leaving out the claims whose charge was waived on or before it. */
        static Late of(Connection c, String sheet, LocalDate today, DatedSettings settings) throws SQLException {
            return new Late(today, settings, waivedBy(c, sheet, today));
        }

        /**
         * A claim's live due as {@link #liveDue(BigDecimal, BigDecimal, BigDecimal, String, LocalDate, LocalDate, String, RoundingMode)},
         * but with no late charge when the claim's charge is waived.
         */
        BigDecimal liveDue(Long claimId, BigDecimal figure, BigDecimal amount, BigDecimal floor, String status, LocalDate dueBy,
                LocalDate date, String grade, RoundingMode mode) {
            if (figure != null && claimId != null && waived.contains(claimId)) {
                return floored(amount, figure, floor);
            }
            return liveDue(figure, amount, floor, status, dueBy, date, grade, mode);
        }

        /**
         * The charge on {@code figure} for a claim of {@code status} due by {@code dueBy}; zero when not overdue,
         * and zero for a correction (a negative figure), which takes no late charge.
         */
        BigDecimal charge(BigDecimal figure, String status, LocalDate dueBy, LocalDate date, String grade, RoundingMode mode) {
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            if (figure == null || figure.signum() < 0 || today == null || !isOpen(status)) {
                return total;
            }
            // the 30-day boundaries count from the due-by plus the grace of the claim's grade on its date
            dueBy = settings.gracedDueBy(grade, date, dueBy);
            long days = ChronoUnit.DAYS.between(dueBy, today);
            long periods = days > 0 ? days / 30 : 0;
            // each full 30 days adds the late percent in force on its boundary date of the figure plus the
            // charges before it, rounded like the claim
            for (long k = 1; k <= periods; k++) {
                BigDecimal pct = settings.latePctOn(dueBy.plusDays(30 * k));
                if (pct.signum() != 0) {
                    // compounding: of the figure plus the charges of the boundaries before this one
                    total = total.add(figure.add(total).multiply(pct).movePointLeft(2).setScale(2, mode));
                }
            }
            return total;
        }

        /**
         * A claim's live due: its figure (the rate figure) raised to the floor in force on its date, plus the
         * late charge worked out on that floored figure; a correction (a negative amount) has no floor and
         * no charge. Null when there is no figure.
         */
        BigDecimal liveDue(BigDecimal figure, BigDecimal amount, BigDecimal floor, String status, LocalDate dueBy, LocalDate date,
                String grade, RoundingMode mode) {
            return figure == null ? null : withCharge(floored(amount, figure, floor), status, dueBy, date, grade, mode);
        }

        /** The figure with its late charge on top; null when there is no figure. */
        BigDecimal withCharge(BigDecimal figure, String status, LocalDate dueBy, LocalDate date, String grade, RoundingMode mode) {
            return figure == null ? null : figure.add(charge(figure, status, dueBy, date, grade, mode));
        }

        /** Whether a claim of {@code status} due by {@code dueBy} is overdue: open, and its due-by plus its grade's grace (see {@link #charge}) before today. */
        boolean overdue(String status, LocalDate dueBy, LocalDate date, String grade) {
            return isOpen(status) && today != null && settings.gracedDueBy(grade, date, dueBy).isBefore(today);
        }
    }

    /** The ids of the sheet's claims whose late charge was waived on or before {@code day} (every waived one when null). */
    static java.util.Set<Long> waivedBy(Connection c, String sheet, LocalDate day) throws SQLException {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND waived AND (? IS NULL OR waived_on IS NULL OR waived_on <= ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, day == null ? null : Date.valueOf(day));
            ps.setDate(3, day == null ? null : Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /**
     * The SQL column (over claim {@code c}) of the date a claim rounds by: its own date, or for a
     * correction the date of the claim of the same person it corrects.
     */
    static final String ROUND_DATE = "COALESCE((SELECT o.claim_date FROM claim o WHERE o.sheet_id = c.sheet_id"
            + " AND o.person_id = c.person_id AND o.claim_number = c.corrects), c.claim_date)";

    /**
     * The sheet's rounding policy: a claim whose rounding date has a rounding mode in force on it (dated) rounds its
     * live figures by that mode; with none, by the policy date (when blank, the sheet's today): before it half up,
     * on or after it half to even.
     */
    record Policy(LocalDate date, DatedSettings dated) {
        static Policy of(Connection c, String sheet) throws SQLException {
            try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(policy_date, today) FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    return new Policy(rs.next() ? rs.getDate(1).toLocalDate() : null, DatedSettings.of(c, sheet));
                }
            }
        }

        RoundingMode mode(LocalDate roundDate) {
            String set = dated == null ? null : dated.on(SettingsController.ROUNDING, roundDate);
            if ("half-up".equals(set)) {
                return RoundingMode.HALF_UP;
            }
            if ("half-even".equals(set)) {
                return RoundingMode.HALF_EVEN;
            }
            return date != null && roundDate.isBefore(date) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
        }
    }
}
