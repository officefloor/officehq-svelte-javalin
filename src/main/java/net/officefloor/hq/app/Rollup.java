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
 * The sheet's figures as the screen shows them: each person's claimed, due-total and overdue-total
 * (the dues of their overdue claims that count, before any cap), and the sheet's claimed-total,
 * due-total and overdue-total. A change of the sheet's today that moves a claim into or out of
 * overdue moves an overdue-total, so it too is followed by lines. A change takes a {@link #take snapshot} before and after
 * itself, in its own transaction, and appends {@link #lines} for what moved after its own record:
 * one ROLLUP line per person whose figures changed (in the order they were added), then a TOTALS
 * line when the sheet's totals changed, then one ALERT line per person (in list order) whose due-total
 * went from at or below the sheet's alert threshold (or none) to above it.
 *
 * <p>The figures are worked out exactly as the screen works them out (People.svelte).
 */
final class Rollup {

    private Rollup() {
    }

    /**
     * A person's figures; {@code dueTotal} is null for n/a. {@code score} is their score as the screen
     * shows it: the dues of their SETTLED claims that count, over 100, minus 5 for every overdue claim
     * of theirs that counts, rounded half to even. {@code overdueCount} is how many of their claims
     * that count are overdue. {@code settledTotal} and {@code openTotal} are their settled-total and
     * open-total as the screen shows them (the own parts of their SETTLED, and of their OPEN and PENDING,
     * claims that count, plus their parts of the claims shared with them); {@code cutTotal} their cuts
     * across every pool they are a member of.
     */
    record Figures(String name, BigDecimal claimed, BigDecimal dueTotal, BigDecimal overdueTotal, int score,
            int overdueCount, BigDecimal settledTotal, BigDecimal openTotal, BigDecimal cutTotal) {
    }

    /**
     * The sheet's figures at one moment; people in the order they were added. {@code alertThreshold}
     * is the sheet's alert threshold then (null when off).
     */
    record Snapshot(Map<Long, Figures> people, BigDecimal claimedTotal, BigDecimal dueTotal,
            BigDecimal overdueTotal, BigDecimal alertThreshold) {
    }

    /**
     * A rate of the sheet ({@code level} 0) or of an ancestor ({@code level} levels up);
     * {@code forwardAfter} is set for a forward-only rate: it applies only to claims whose added_seq is
     * above it (see {@link #appliesTo}).
     */
    private record RateRow(String grade, BigDecimal pct, LocalDate from, LocalDate to, int level, Long forwardAfter) {
    }

    /**
     * Whether the rate applies to a claim added at {@code addedSeq} (null: to no claim in particular,
     * as the rate in force is shown): a rate that is not forward-only applies to every claim; a
     * forward-only one only to the claims added after it was saved.
     */
    private static boolean appliesTo(RateRow rate, Long addedSeq) {
        return rate.forwardAfter() == null || addedSeq == null || addedSeq > rate.forwardAfter();
    }

    /** The added_seq of each of the sheet's claims, by claim id. */
    static Map<Long, Long> addedSeqs(Connection c, String sheet) throws SQLException {
        Map<Long, Long> seqs = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, added_seq FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    seqs.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        return seqs;
    }

    /**
     * Locks the sheet's row until the transaction ends, so changes to one sheet happen one at a
     * time and each one's before and after figures are its own. Refuses an unknown sheet.
     */
    static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
        }
    }

    /** The sheet's figures as the store (and this transaction) holds them now. */
    static Snapshot take(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        List<RateRow> rates = rates(c, sheet);
        Map<Long, Long> seqs = addedSeqs(c, sheet);
        Late late = Late.of(c, sheet);
        DatedSettings floor = late.settings();
        Map<Long, BigDecimal> cuts = cutTotals(c, sheet);
        Map<Long, List<ClaimController.Claim>> claimsByPerson = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + " FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimController.Claim claim = ClaimController.claimOf(rs);
                    claimsByPerson.computeIfAbsent(claim.personId(), k -> new ArrayList<>()).add(claim);
                }
            }
        }
        Map<Long, java.util.NavigableMap<LocalDate, String>> grades = Grades.dated(c, sheet);
        Map<Long, List<Holds.Hold>> holds = Holds.bySheet(c, sheet);
        Map<Long, Figures> people = new LinkedHashMap<>();
        BigDecimal claimedTotal = zero();
        List<BigDecimal> dues = new ArrayList<>();
        List<BigDecimal> overdues = new ArrayList<>();
        List<PersonRow> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, retired_from FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new PersonRow(rs.getLong(1), rs.getString(2), rs.getString(3), localDate(rs.getDate(4))));
                }
            }
        }
        // the parts of shared claims: what each holder takes of the claims that count, and what each
        // claim's own person gives up of them
        Shared shared = shared(rows, claimsByPerson, holds, grades, rates, floor, late, seqs, today);
        Map<Long, BigDecimal> sharedIn = shared.in();
        Map<Long, BigDecimal> sharedOut = shared.out();
        for (PersonRow row : rows) {
            long id = row.id();
            String first = row.grade();
            java.util.NavigableMap<LocalDate, String> dated = grades.get(id);
            List<Holds.Hold> held = holds.get(id);
            LocalDate retiredFrom = row.retiredFrom();
            BigDecimal claimed = zero();
            BigDecimal due = zero();
            BigDecimal overdue = zero();
            BigDecimal settled = zero();
            BigDecimal settledOwn = zero();
            BigDecimal openOwn = zero();
            int overdueCount = 0;
            boolean keepsFigure = false;
            LocalDate latest = null; // the date of the person's latest claim that counts
            for (ClaimController.Claim claim : claimsByPerson.getOrDefault(id, List.of())) {
                // a correction counts toward due but not toward claimed; a hold leaves the
                // claim in claimed and takes only its due out
                if (claim.corrects() == null && countsClaimed(claim, retiredFrom, today)) {
                    claimed = claimed.add(new BigDecimal(claim.amount()));
                }
                if (!countsLive(claim, held, retiredFrom, today)) {
                    continue;
                }
                LocalDate claimDate = LocalDate.parse(claim.date());
                if (latest == null || claimDate.isAfter(latest)) {
                    latest = claimDate;
                }
                String grade = Grades.on(first, dated, claimDate);
                BigDecimal figure = due(claim, grade, rates, floor, late, seqs.get(claim.id()));
                if (late.overdue(claim)) {
                    overdueCount++;
                }
                if (figure == null) {
                    continue;
                }
                BigDecimal own = figure.subtract(sharedOut.getOrDefault(claim.id(), zero()));
                due = due.add(own);
                if (claim.status().equals("SETTLED")) {
                    settledOwn = settledOwn.add(own);
                } else if (isOpen(claim)) {
                    openOwn = openOwn.add(own);
                }
                // a correction is left out of the score's settled figures
                if (claim.status().equals("SETTLED") && claim.corrects() == null) {
                    settled = settled.add(figure);
                }
                if (late.overdue(claim)) {
                    overdue = overdue.add(figure);
                }
                // a settled or stated figure, one worked at a grade other than today's, or
                // one dated on or before today (at a rate that has since ended) is kept
                // whatever today's grade's rate does
                if ((claim.status().equals("SETTLED") && claim.settledDue() != null)
                        || (boundByStatement(claim) && claim.statedDue() != null)
                        || !grade.equals(Grades.on(first, dated, today))
                        || !LocalDate.parse(claim.date()).isAfter(today)) {
                    keepsFigure = true;
                }
            }
            BigDecimal taken = sharedIn.get(id);
            if (taken != null) {
                // a holder's parts of the claims shared with them are kept whatever their own rate does
                due = due.add(taken);
                keepsFigure = true;
            }
            if (rateOn(rates, Grades.on(first, dated, today), today, null) == null && !keepsFigure) {
                due = null;
            }
            settledOwn = settledOwn.add(shared.inSettled().getOrDefault(id, zero()));
            openOwn = openOwn.add(shared.inOpen().getOrDefault(id, zero()));
            BigDecimal cut = cuts.getOrDefault(id, zero());
            // the cap in force on the date of the person's latest claim that counts
            due = capped(due, floor.capOfLatest(latest, today), cut);
            people.put(id, new Figures(row.name(), claimed, due, overdue,
                    score(settled, overdueCount), overdueCount, settledOwn, openOwn, cut));
            claimedTotal = claimedTotal.add(claimed);
            overdues.add(overdue);
            if (due != null) {
                dues.add(due);
            }
        }
        return new Snapshot(people, claimedTotal, trimmedSum(dues), trimmedSum(overdues),
                SettingsController.alertThreshold(c, sheet));
    }

    /**
     * The parts of shared claims: {@code in}, what each holder (by person id) takes of the claims
     * that count; {@code out}, what each claim's (by claim id) own person gives up of it;
     * {@code inSettled} and {@code inOpen}, the part of {@code in} taken of SETTLED claims, and of
     * OPEN and PENDING ones.
     */
    record Shared(Map<Long, BigDecimal> in, Map<Long, BigDecimal> out, Map<Long, BigDecimal> inSettled,
            Map<Long, BigDecimal> inOpen) {
    }

    /** The parts of the sheet's shared claims on its today, as {@link #take} counts them. */
    static Shared shared(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<ClaimController.Claim>> claimsByPerson = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + " FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimController.Claim claim = ClaimController.claimOf(rs);
                    claimsByPerson.computeIfAbsent(claim.personId(), k -> new ArrayList<>()).add(claim);
                }
            }
        }
        List<PersonRow> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, retired_from FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new PersonRow(rs.getLong(1), rs.getString(2), rs.getString(3), localDate(rs.getDate(4))));
                }
            }
        }
        Late late = Late.of(c, sheet);
        return shared(rows, claimsByPerson, Holds.bySheet(c, sheet), Grades.dated(c, sheet), rates(c, sheet),
                late.settings(), late, addedSeqs(c, sheet), today);
    }

    private static Shared shared(List<PersonRow> rows, Map<Long, List<ClaimController.Claim>> claimsByPerson,
            Map<Long, List<Holds.Hold>> holds, Map<Long, java.util.NavigableMap<LocalDate, String>> grades,
            List<RateRow> rates, DatedSettings floor, Late late, Map<Long, Long> seqs, LocalDate today) {
        Map<Long, BigDecimal> in = new HashMap<>();
        Map<Long, BigDecimal> out = new HashMap<>();
        Map<Long, BigDecimal> inSettled = new HashMap<>();
        Map<Long, BigDecimal> inOpen = new HashMap<>();
        Map<Long, PersonRow> onSheet = new HashMap<>();
        for (PersonRow row : rows) {
            onSheet.put(row.id(), row);
        }
        for (PersonRow row : rows) {
            for (ClaimController.Claim claim : claimsByPerson.getOrDefault(row.id(), List.of())) {
                if (claim.shares().isEmpty() || !countsLive(claim, holds.get(row.id()), row.retiredFrom(), today)) {
                    continue;
                }
                String grade = Grades.on(row.grade(), grades.get(row.id()), LocalDate.parse(claim.date()));
                BigDecimal figure = due(claim, grade, rates, floor, late, seqs.get(claim.id()));
                if (figure == null) {
                    continue;
                }
                // a settled claim keeps its parts as frozen with its due; otherwise each holder's
                // part is worked at the rate of their own grade in force on the claim's date
                boolean frozen = claim.status().equals("SETTLED") && claim.settledDue() != null;
                LocalDate date = LocalDate.parse(claim.date());
                for (ClaimController.Share share : claim.shares()) {
                    PersonRow holder = onSheet.get(share.personId());
                    if (holder == null) {
                        continue;
                    }
                    BigDecimal part;
                    if (frozen) {
                        part = sharePart(figure, share.share());
                    } else {
                        String holderGrade = Grades.on(holder.grade(), grades.get(holder.id()), date);
                        RateRow rate = rateOn(rates, holderGrade, date, seqs.get(claim.id()));
                        part = holderPart(claim, share.share(), rate == null ? null : rate.pct(),
                                late.rounding().modeOf(claim));
                    }
                    if (part == null) {
                        // their grade has no rate: a part of 0.00, which keeps no figure for them
                        continue;
                    }
                    in.merge(share.personId(), part, BigDecimal::add);
                    out.merge(claim.id(), part, BigDecimal::add);
                    if (claim.status().equals("SETTLED")) {
                        inSettled.merge(share.personId(), part, BigDecimal::add);
                    } else if (isOpen(claim)) {
                        inOpen.merge(share.personId(), part, BigDecimal::add);
                    }
                }
            }
        }
        return new Shared(in, out, inSettled, inOpen);
    }

    /** A person as {@link #take} reads them. */
    private record PersonRow(long id, String name, String grade, LocalDate retiredFrom) {
    }

    /**
     * A holder's part of an unsettled shared claim: the claim's amount times their share divided by
     * 100, times the rate of the holder's own grade ({@code pct}, null for none: 0.00) divided by 100,
     * rounded like the claim; null when their grade has no rate (a part of 0.00).
     */
    static BigDecimal holderPart(ClaimController.Claim claim, String share, BigDecimal pct,
            java.math.RoundingMode mode) {
        if (pct == null) {
            return null;
        }
        return new BigDecimal(claim.amount()).multiply(new BigDecimal(share)).multiply(pct).movePointLeft(4)
                .setScale(2, mode);
    }

    /**
     * A holder's part of a settled claim's frozen due: the due times their share (a percent) divided by 100,
     * rounded to the cent half to even.
     */
    static BigDecimal sharePart(BigDecimal due, String share) {
        return due.multiply(new BigDecimal(share)).divide(new BigDecimal(100))
                .setScale(2, java.math.RoundingMode.HALF_EVEN);
    }

    /**
     * A sheet total of the people's figures: added up, leaving out the single highest and the single
     * lowest when three or more people have a figure (as the screen has it).
     */
    static BigDecimal trimmedSum(List<BigDecimal> figures) {
        BigDecimal sum = zero();
        for (BigDecimal f : figures) {
            sum = sum.add(f);
        }
        if (figures.size() < 3) {
            return sum;
        }
        BigDecimal max = figures.stream().max(BigDecimal::compareTo).orElseThrow();
        BigDecimal min = figures.stream().min(BigDecimal::compareTo).orElseThrow();
        return sum.subtract(max).subtract(min);
    }

    /**
     * A period's due-total as the screen works it out: the dues of the claims due by from {@code from}
     * to {@code to}, both inclusive, that count by their status at the end of {@code to} (see
     * {@link #periodTotals}); a claim with no figure adds nothing.
     */
    static BigDecimal periodTotal(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        BigDecimal total = zero();
        for (BigDecimal figure : periodTotals(c, sheet, from, to).values()) {
            total = total.add(figure);
        }
        return total;
    }

    /**
     * Each person's due-total for the period from {@code from} to {@code to}: the due (as it is now)
     * of their claims whose due-by is in it that count {@link #countsAtEnd at the period's end}, for every
     * person on the sheet (0.00 when none), by person id in the order they were added.
     */
    static Map<Long, BigDecimal> periodTotals(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        List<RateRow> rates = rates(c, sheet);
        Map<Long, Long> seqs = addedSeqs(c, sheet);
        Late late = Late.of(c, sheet);
        DatedSettings floor = late.settings();
        Map<Long, java.util.NavigableMap<LocalDate, String>> grades = Grades.dated(c, sheet);
        Map<Long, List<Holds.Hold>> holds = Holds.bySheet(c, sheet);
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        Map<Long, LocalDate> retired = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    totals.put(rs.getLong(1), zero());
                    LocalDate retiredFrom = localDate(rs.getDate(2));
                    if (retiredFrom != null) {
                        retired.put(rs.getLong(1), retiredFrom);
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + ", (SELECT p.grade FROM person p WHERE p.id = person_id) "
                        + "FROM claim WHERE sheet_id = ? AND due_by >= ? AND due_by <= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            ps.setDate(3, Date.valueOf(to));
            Map<Long, String> atEnd = statusesOn(c, sheet, to);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimController.Claim claim = ClaimController.claimOf(rs);
                    if (!countsAtEnd(claim, atEnd.get(claim.id()), holds.get(claim.personId()),
                            retired.get(claim.personId()), late.today())) {
                        continue;
                    }
                    String grade = Grades.on(rs.getString(ClaimController.CLAIM_COLUMN_COUNT + 1), grades.get(claim.personId()),
                            LocalDate.parse(claim.date()));
                    BigDecimal figure = due(claim, grade, rates, floor, late, seqs.get(claim.id()));
                    if (figure != null) {
                        totals.merge(claim.personId(), figure, BigDecimal::add);
                    }
                }
            }
        }
        return totals;
    }

    /**
     * Each person's open figure at {@code end}: the due (as it is now) of their claims belonging to a
     * period of the sheet that starts from {@code first} to {@code last} (a fiscal year's periods), OPEN
     * or PENDING at the end of {@code end} by the status log, that count {@link #countsAtEnd at its end},
     * for every person on the sheet (0.00 when none), by person id in the order they were added.
     */
    static Map<Long, BigDecimal> openAtEnd(Connection c, String sheet, LocalDate first, LocalDate last, LocalDate end)
            throws SQLException {
        List<RateRow> rates = rates(c, sheet);
        Map<Long, Long> seqs = addedSeqs(c, sheet);
        Late late = Late.of(c, sheet);
        DatedSettings floor = late.settings();
        Map<Long, java.util.NavigableMap<LocalDate, String>> grades = Grades.dated(c, sheet);
        Map<Long, List<Holds.Hold>> holds = Holds.bySheet(c, sheet);
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        Map<Long, LocalDate> retired = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    totals.put(rs.getLong(1), zero());
                    LocalDate retiredFrom = localDate(rs.getDate(2));
                    if (retiredFrom != null) {
                        retired.put(rs.getLong(1), retiredFrom);
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + ", (SELECT p.grade FROM person p WHERE p.id = person_id) "
                        + "FROM claim WHERE sheet_id = ? AND EXISTS (SELECT 1 FROM period o WHERE o.sheet_id = claim.sheet_id "
                        + "AND o.from_date <= claim.due_by AND o.to_date >= claim.due_by AND o.from_date >= ? "
                        + "AND o.from_date <= ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(first));
            ps.setDate(3, Date.valueOf(last));
            Map<Long, String> atEnd = statusesOn(c, sheet, end);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimController.Claim claim = ClaimController.claimOf(rs);
                    String status = atEnd.get(claim.id());
                    if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                        continue;
                    }
                    if (!totals.containsKey(claim.personId())
                            || !countsAtEnd(claim, status, holds.get(claim.personId()), retired.get(claim.personId()),
                                    late.today())) {
                        continue;
                    }
                    String grade = Grades.on(rs.getString(ClaimController.CLAIM_COLUMN_COUNT + 1), grades.get(claim.personId()),
                            LocalDate.parse(claim.date()));
                    BigDecimal figure = due(claim, grade, rates, floor, late, seqs.get(claim.id()));
                    if (figure != null) {
                        totals.merge(claim.personId(), figure, BigDecimal::add);
                    }
                }
            }
        }
        return totals;
    }

    /**
     * Each person's carried figure for the period from {@code from} to {@code to}: the due (as it is
     * now) of their claims belonging to a period of the sheet that ends before this one starts, OPEN or
     * PENDING at the end of {@code to} by the status log, that count {@link #countsAtEnd at its end},
     * for every person on the sheet (0.00 when none), by person id in the order they were added.
     */
    static Map<Long, BigDecimal> periodCarried(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        List<RateRow> rates = rates(c, sheet);
        Map<Long, Long> seqs = addedSeqs(c, sheet);
        Late late = Late.of(c, sheet);
        DatedSettings floor = late.settings();
        Map<Long, java.util.NavigableMap<LocalDate, String>> grades = Grades.dated(c, sheet);
        Map<Long, List<Holds.Hold>> holds = Holds.bySheet(c, sheet);
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        Map<Long, LocalDate> retired = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    totals.put(rs.getLong(1), zero());
                    LocalDate retiredFrom = localDate(rs.getDate(2));
                    if (retiredFrom != null) {
                        retired.put(rs.getLong(1), retiredFrom);
                    }
                }
            }
        }
        // the claims due by a day in a period of the sheet that ends before this one starts
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + ", (SELECT p.grade FROM person p WHERE p.id = person_id) "
                        + "FROM claim WHERE sheet_id = ? AND EXISTS (SELECT 1 FROM period o WHERE o.sheet_id = claim.sheet_id "
                        + "AND o.from_date <= claim.due_by AND o.to_date >= claim.due_by AND o.to_date < ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            Map<Long, String> atEnd = statusesOn(c, sheet, to);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimController.Claim claim = ClaimController.claimOf(rs);
                    String status = atEnd.get(claim.id());
                    if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                        continue;
                    }
                    if (!countsAtEnd(claim, status, holds.get(claim.personId()), retired.get(claim.personId()),
                            late.today())) {
                        continue;
                    }
                    String grade = Grades.on(rs.getString(ClaimController.CLAIM_COLUMN_COUNT + 1), grades.get(claim.personId()),
                            LocalDate.parse(claim.date()));
                    BigDecimal figure = due(claim, grade, rates, floor, late, seqs.get(claim.id()));
                    if (figure != null) {
                        totals.merge(claim.personId(), figure, BigDecimal::add);
                    }
                }
            }
        }
        // the opening balances pasted for the people for this period
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT o.person_id, SUM(o.amount) FROM period_opening o JOIN period p ON p.id = o.period_id "
                        + "WHERE o.sheet_id = ? AND p.from_date = ? AND p.to_date = ? GROUP BY o.person_id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            ps.setDate(3, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (totals.containsKey(rs.getLong(1))) {
                        totals.merge(rs.getLong(1), rs.getBigDecimal(2).setScale(2), BigDecimal::add);
                    }
                }
            }
        }
        return totals;
    }

    /**
     * Whether the claim counts in the live totals, given its person's holds (may be null), their
     * retirement date (null: not retired) and the sheet's today: a {@link #deferred} claim does not;
     * otherwise OPEN, PENDING and SETTLED claims do, except that an OPEN or PENDING claim
     * {@link #heldOut held out} does not, unless a statement binds it (then it counts whatever its date).
     */
    static boolean countsLive(ClaimController.Claim claim, List<Holds.Hold> personHolds, LocalDate retiredFrom,
            LocalDate today) {
        if (deferred(claim, today)) {
            return false;
        }
        if (claim.status().equals("SETTLED")) {
            return true;
        }
        return isOpen(claim) && (boundByStatement(claim) || !heldOut(claim, personHolds, retiredFrom, today));
    }

    /**
     * Whether the claim adds to claimed (corrections aside): as {@link #countsLive}, except that a hold
     * (the person's or the claim's own) does not take it out; a reached retirement date still does.
     */
    static boolean countsClaimed(ClaimController.Claim claim, LocalDate retiredFrom, LocalDate today) {
        if (deferred(claim, today)) {
            return false;
        }
        if (claim.status().equals("SETTLED")) {
            return true;
        }
        return isOpen(claim) && (boundByStatement(claim) || retiredFrom == null || today.isBefore(retiredFrom));
    }

    /**
     * Whether an open claim is left out of the live totals: its person's retirement date has been
     * reached (the sheet's today on or after it). A hold (the person's or the claim's own) no longer
     * takes a claim out of any total; it only takes the person out of the pools' cuts.
     */
    static boolean heldOut(ClaimController.Claim claim, List<Holds.Hold> personHolds, LocalDate retiredFrom,
            LocalDate today) {
        return retiredFrom != null && !today.isBefore(retiredFrom);
    }

    private static LocalDate localDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    /**
     * Each claim's status at the end of {@code end}, as its status log records it: the status of its
     * last log line dated on or before {@code end}, by claim id; a claim with no such line (added
     * after {@code end}) has none.
     */
    static Map<Long, String> statusesOn(Connection c, String sheet, LocalDate end) throws SQLException {
        Map<Long, String> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT l.claim_id, l.status FROM claim_log l JOIN claim k ON k.id = l.claim_id "
                        + "WHERE k.sheet_id = ? AND l.on_date <= ? ORDER BY l.id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(end));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.put(rs.getLong(1), rs.getString(2));
                }
            }
        }
        return by;
    }

    /**
     * Whether the claim counts in a period's totals, given its status at the end of the period's
     * last day ({@code statusAtEnd}, null when it did not exist then): it does when that status was
     * OPEN, PENDING or SETTLED, except that a claim deferred now does not, and one open then and
     * still open now and {@link #heldOut held out}, does not unless a statement binds it.
     */
    static boolean countsAtEnd(ClaimController.Claim claim, String statusAtEnd, List<Holds.Hold> personHolds,
            LocalDate retiredFrom, LocalDate today) {
        if (statusAtEnd == null || deferred(claim, today)) {
            return false;
        }
        if (statusAtEnd.equals("SETTLED")) {
            return true;
        }
        return (statusAtEnd.equals("OPEN") || statusAtEnd.equals("PENDING"))
                && (!isOpen(claim) || boundByStatement(claim) || !heldOut(claim, personHolds, retiredFrom, today));
    }

    /**
     * Whether the claim is deferred now: OPEN (or SETTLED while a statement bound it), with a
     * deferred-until date the sheet's today has not reached, and not bound by a statement. Until then
     * it counts in no total, is not overdue, cannot be settled and is left unbound by a statement;
     * from that day on it is an OPEN claim like any other. A claim a statement binds is not deferred
     * while bound: the deferral takes effect only once the binding ends (the statement is cancelled,
     * or the next one leaves it unbound), and a claim settled while bound is then deferred too.
     */
    static boolean deferred(ClaimController.Claim claim, LocalDate today) {
        return (claim.status().equals("OPEN") || claim.status().equals("SETTLED")) && !boundByStatement(claim)
                && claim.deferredUntil() != null && today.isBefore(LocalDate.parse(claim.deferredUntil()));
    }

    /**
     * Whether the claim is open: OPEN, or PENDING a steward's approval (handled as open in every
     * total, overdue and late charge, and by a hold).
     */
    static boolean isOpen(ClaimController.Claim claim) {
        return claim.status().equals("OPEN") || claim.status().equals("PENDING");
    }

    /**
     * Whether the claim shows and totals the figure its last statement bound it to: a stated claim
     * (PENDING ones included).
     */
    static boolean boundByStatement(ClaimController.Claim claim) {
        return claim.stated();
    }

    /** The sheet's rates (level 0), then those of the sheets it takes rates from, nearest first (see {@link Parents#rateChain}). */
    private static List<RateRow> rates(Connection c, String sheet) throws SQLException {
        List<RateRow> rates = new ArrayList<>();
        List<String> chain = new ArrayList<>();
        chain.add(sheet);
        chain.addAll(Parents.rateChain(c, sheet));
        for (int level = 0; level < chain.size(); level++) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, pct, from_date, to_date, forward_after FROM rate WHERE sheet_id = ?")) {
                ps.setString(1, chain.get(level));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Date from = rs.getDate(3);
                        Date to = rs.getDate(4);
                        rates.add(new RateRow(rs.getString(1), rs.getBigDecimal(2),
                                from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate(), level,
                                rs.getObject(5, Long.class)));
                    }
                }
            }
        }
        return rates;
    }

    /** The audit lines for what moved between {@code before} and {@code after}; empty when nothing did. */
    static List<String> lines(Snapshot before, Snapshot after, String sheet, String user) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was != null && same(was.claimed(), now.claimed()) && same(was.dueTotal(), now.dueTotal())
                    && same(was.overdueTotal(), now.overdueTotal())) {
                continue;
            }
            lines.add(Audit.entry("ROLLUP", sheet, user, "person=" + now.name(),
                    "claimed=" + now.claimed().toPlainString(), "due-total=" + format(now.dueTotal()),
                    "overdue-total=" + now.overdueTotal().toPlainString()));
        }
        if (!same(before.claimedTotal(), after.claimedTotal()) || !same(before.dueTotal(), after.dueTotal())
                || !same(before.overdueTotal(), after.overdueTotal())) {
            lines.add(Audit.entry("TOTALS", sheet, user, "claimed-total=" + after.claimedTotal().toPlainString(),
                    "due-total=" + after.dueTotal().toPlainString(),
                    "overdue-total=" + after.overdueTotal().toPlainString()));
        }
        if (!lines.isEmpty() && after.alertThreshold() != null) {
            BigDecimal threshold = after.alertThreshold();
            for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
                Figures now = e.getValue();
                Figures was = before.people().get(e.getKey());
                boolean wasAbove = was != null && was.dueTotal() != null && was.dueTotal().compareTo(threshold) > 0;
                boolean isAbove = now.dueTotal() != null && now.dueTotal().compareTo(threshold) > 0;
                if (isAbove && !wasAbove) {
                    lines.add(Audit.entry("ALERT", sheet, user, "name=" + now.name(),
                            "due-total=" + format(now.dueTotal())));
                }
            }
        }
        return lines;
    }

    /** A score: the settled dues (corrections left out) over 100, minus 5 per overdue claim, rounded half to even. */
    static int score(BigDecimal settled, int overdueCount) {
        return settled.subtract(BigDecimal.valueOf(500L * overdueCount))
                .divide(BigDecimal.valueOf(100))
                .setScale(0, java.math.RoundingMode.HALF_EVEN).intValueExact();
    }

    /** One SCORE line per person, in list order, with their score as {@code at} holds it. */
    static List<String> scoreLines(Snapshot at, String sheet, String user) {
        List<String> lines = new ArrayList<>();
        for (Figures f : at.people().values()) {
            lines.add(Audit.entry("SCORE", sheet, user, "name=" + f.name(), "score=" + f.score()));
        }
        return lines;
    }

    /** One SNAPSHOT line per person, in list order, with their due-total as {@code at} holds it. */
    static List<String> snapshotLines(Snapshot at, String sheet, String user) {
        List<String> lines = new ArrayList<>();
        for (Figures f : at.people().values()) {
            lines.add(Audit.entry("SNAPSHOT", sheet, user, "name=" + f.name(), "due-total=" + format(f.dueTotal())));
        }
        return lines;
    }

    /**
     * Stores one snapshot per person, in list order, as {@link #snapshotLines} writes them: the day being
     * left and their due-total, with the day the sheet's today moved onto ({@code movedTo}).
     */
    static void keepSnapshots(Connection c, Snapshot at, String sheet, LocalDate day, LocalDate movedTo)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_snapshot (sheet_id, person_id, taken_for, due_total, taken_on) VALUES (?, ?, ?, ?, ?)")) {
            for (Map.Entry<Long, Figures> e : at.people().entrySet()) {
                ps.setString(1, sheet);
                ps.setLong(2, e.getKey());
                ps.setDate(3, Date.valueOf(day));
                ps.setBigDecimal(4, e.getValue().dueTotal());
                ps.setDate(5, Date.valueOf(movedTo));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /**
     * The claim's due as the screen shows it now: its figure (at its person's grade in force on the
     * claim's date) plus the late charge on it; null for n/a.
     */
    static BigDecimal dueOf(Connection c, String sheet, ClaimController.Claim claim) throws SQLException {
        String grade = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + Grades.onSql("p", "?") + " FROM person p WHERE p.id = ? AND p.sheet_id = ?")) {
            ps.setDate(1, Date.valueOf(LocalDate.parse(claim.date())));
            ps.setLong(2, claim.personId());
            ps.setString(3, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    grade = rs.getString(1);
                }
            }
        }
        if (grade == null) {
            return null;
        }
        Late late = Late.of(c, sheet);
        Long seq = addedSeqs(c, sheet).get(claim.id());
        return due(claim, grade, rates(c, sheet), late.settings(), late, seq);
    }

    /**
     * A counting claim's due: a settled claim's frozen due; otherwise its floored figure (the floor in force
     * on its date at least) plus the late charge on that (a correction: its figure alone); null for n/a.
     */
    private static BigDecimal due(ClaimController.Claim claim, String grade, List<RateRow> rates,
            DatedSettings floor, Late late, Long addedSeq) {
        if (claim.status().equals("SETTLED") && claim.settledDue() != null) {
            return new BigDecimal(claim.settledDue());
        }
        return late.liveDue(claim, figure(claim, grade, rates, floor, late.rounding(), addedSeq));
    }

    /**
     * A counting claim's figure: its settled due, else its stated figure, else its
     * amount at its rate (before any late charge or floor).
     */
    private static BigDecimal figure(ClaimController.Claim claim, String grade, List<RateRow> rates,
            DatedSettings floor, Rounding rounding, Long addedSeq) {
        if (claim.status().equals("SETTLED") && claim.settledDue() != null) {
            return new BigDecimal(claim.settledDue());
        }
        if (boundByStatement(claim)) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        RateRow rate = rateOn(rates, grade, LocalDate.parse(claim.date()), addedSeq);
        if (rate == null) {
            return null;
        }
        return new BigDecimal(claim.amount()).multiply(rate.pct()).movePointLeft(2)
                .setScale(2, rounding.modeOf(claim));
    }

    /**
     * The grade's rate in force on {@code date}: the sheet's own when it has one in force then, else
     * the nearest ancestor's; null when none. Only the rates that apply to a claim added at
     * {@code addedSeq} are looked at (null: every rate, as the rate in force is shown).
     */
    private static RateRow rateOn(List<RateRow> rates, String grade, LocalDate date, Long addedSeq) {
        int top = rates.stream().mapToInt(RateRow::level).max().orElse(0);
        for (int level = 0; level <= top; level++) {
            RateRow rate = rateOn(rates, grade, date, level, addedSeq);
            if (rate != null) {
                return rate;
            }
        }
        return null;
    }

    /**
     * The grade's rate at {@code level} in force on {@code date}: the latest from-date on or before
     * it, unless that rate's to-date is before {@code date}; null when none.
     */
    private static RateRow rateOn(List<RateRow> rates, String grade, LocalDate date, int level, Long addedSeq) {
        RateRow best = null;
        for (RateRow r : rates) {
            if (r.level() != level || !r.grade().equals(grade) || (r.from() != null && r.from().isAfter(date))
                    || !appliesTo(r, addedSeq)) {
                continue;
            }
            if (best == null || (best.from() != null && r.from() != null && r.from().isAfter(best.from()))
                    || (best.from() == null && r.from() != null)) {
                best = r;
            }
        }
        if (best != null && best.to() != null && best.to().isBefore(date)) {
            return null;
        }
        return best;
    }

    /** What a candidate rate would do: how many claims would show a different due, and by how much in all. */
    record Preview(int count, BigDecimal diff) {
    }

    /**
     * What the sheet's OPEN and PENDING claims of people on {@code grade} (the grade in force on each
     * claim's date) would show were {@code pct} that grade's rate on every date: the number whose due
     * would differ, and the sum of new due minus current due (n/a counting as 0.00). A claim bound by a
     * statement keeps its figure; settled claims are not looked at. Nothing is written.
     */
    static Preview preview(Connection c, String sheet, String grade, BigDecimal pct) throws SQLException {
        List<RateRow> rates = rates(c, sheet);
        List<RateRow> candidate = new ArrayList<>();
        for (RateRow r : rates) {
            if (!r.grade().equals(grade)) {
                candidate.add(r);
            }
        }
        candidate.add(new RateRow(grade, pct, null, null, 0, null));
        Map<Long, Long> seqs = addedSeqs(c, sheet);
        Late late = Late.of(c, sheet);
        DatedSettings floor = late.settings();
        Map<Long, java.util.NavigableMap<LocalDate, String>> grades = Grades.dated(c, sheet);
        int count = 0;
        BigDecimal diff = zero();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + ", (SELECT p.grade FROM person p WHERE p.id = person_id) "
                        + "FROM claim WHERE sheet_id = ? AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClaimController.Claim claim = ClaimController.claimOf(rs);
                    if (!isOpen(claim) || boundByStatement(claim)) {
                        continue;
                    }
                    String on = Grades.on(rs.getString(ClaimController.CLAIM_COLUMN_COUNT + 1),
                            grades.get(claim.personId()), LocalDate.parse(claim.date()));
                    if (!grade.equals(on)) {
                        continue;
                    }
                    Long seq = seqs.get(claim.id());
                    BigDecimal now = due(claim, on, rates, floor, late, seq);
                    BigDecimal then = due(claim, on, candidate, floor, late, seq);
                    if (same(now, then)) {
                        continue;
                    }
                    count++;
                    diff = diff.add(then == null ? zero() : then).subtract(now == null ? zero() : now);
                }
            }
        }
        return new Preview(count, diff.setScale(2));
    }

    /**
     * Each person's cut total: their cuts across every pool they are a member of, added up (a pool
     * that shows no cuts adds nothing), by person id.
     */
    static Map<Long, BigDecimal> cutTotals(Connection c, String sheet) throws SQLException {
        Map<Long, BigDecimal> by = new HashMap<>();
        for (PoolController.Pool pool : PoolController.pools(c, sheet)) {
            for (PoolController.Member m : pool.members()) {
                if (m.personId() == null || m.cut() == null || m.cut().isEmpty()) {
                    continue;
                }
                by.merge(m.personId(), new BigDecimal(m.cut()), BigDecimal::add);
            }
        }
        return by;
    }

    /**
     * A due-total held to the sheet's cap less the person's cut total (not below 0.00; null cap: no
     * cap); n/a (null) is not capped.
     */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap, BigDecimal cutTotal) {
        if (cap == null) {
            return dueTotal;
        }
        BigDecimal room = cap.subtract(cutTotal).max(zero());
        return capped(dueTotal, room);
    }

    /** A due-total held to the sheet's cap (null: no cap); n/a (null) is not capped. */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap) {
        return dueTotal == null || cap == null || dueTotal.compareTo(cap) <= 0 ? dueTotal : cap;
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return Objects.equals(a, b);
        }
        return a.compareTo(b) == 0;
    }

    private static String format(BigDecimal value) {
        return value == null ? "n/a" : value.toPlainString();
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(2);
    }
}
