package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;

/**
 * The late charge on a sheet: an overdue claim (OPEN or PENDING, with its due-by — fixed when it was created — before
 * the sheet's today — or, when its person's grade on its date has grace days in force on that date, its due-by plus
 * them) gains, for every full 30 days it is overdue, the late percent in force on that boundary date (its
 * due-by, plus any grace, plus 30, 60, 90 ... days) of its figure plus the charges of the boundaries before it
 * (compounding), each rounded to cents as the claim's {@link Rounding} says, the
 * charges added up. The charge follows the sheet's today until a statement binds the claim's due
 * as shown, charge included (then the bound due stands until the statement is cancelled), and
 * settling freezes it into the settled due. A claim whose charge a steward waived bears none.
 */
record Late(LocalDate today, DatedSettings settings, Rounding rounding, Map<Long, String> firstGrades,
        Map<Long, NavigableMap<LocalDate, String>> datedGrades) {

    /** The sheet's today, dated settings and people's grades as the store (and this transaction) holds them. */
    static Late of(Connection c, String sheet) throws SQLException {
        Map<Long, String> first = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, grade FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    first.put(rs.getLong(1), rs.getString(2));
                }
            }
        }
        return new Late(SheetController.today(c, sheet), DatedSettings.of(c, sheet), Rounding.of(c, sheet), first,
                Grades.dated(c, sheet));
    }

    /**
     * The date from which a claim's overdue time counts: its due-by plus the grace days in force on
     * its date for its person's grade then (none: its due-by).
     */
    LocalDate overdueFrom(ClaimController.Claim claim) {
        LocalDate dueBy = LocalDate.parse(claim.dueBy());
        LocalDate date = LocalDate.parse(claim.date());
        String first = firstGrades.get(claim.personId());
        String grade = first == null ? null : Grades.on(first, datedGrades.get(claim.personId()), date);
        Integer grace = settings.graceOn(grade, date);
        return grace == null ? dueBy : dueBy.plusDays(grace);
    }

    /** The grade of the claim's person on the claim's date; null when unknown. */
    String gradeOf(ClaimController.Claim claim) {
        String first = firstGrades.get(claim.personId());
        return first == null ? null : Grades.on(first, datedGrades.get(claim.personId()), LocalDate.parse(claim.date()));
    }

    /** Whether the claim is overdue: open, not deferred, with its due-by plus its grace before the sheet's today. */
    boolean overdue(ClaimController.Claim claim) {
        return Rollup.isOpen(claim) && !Rollup.deferred(claim, today) && overdueFrom(claim).isBefore(today);
    }

    /**
     * A live (unsettled) claim's due from its figure: a claim bound by a statement, the due the
     * statement bound (floor and late charge included); otherwise its floored figure (the greater of
     * the floor in force on the claim's date and its rate figure) plus the late charge worked out on
     * that floored figure; a correction is its figure alone
     * (no floor, no charge). Null when it has no figure.
     */
    BigDecimal liveDue(ClaimController.Claim claim, BigDecimal figure) {
        if (Rollup.boundByStatement(claim)) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        if (figure == null) {
            return null;
        }
        if (claim.correction()) {
            return figure;
        }
        // the floor first, then the late charge worked out on the floored figure
        BigDecimal floored = ClaimController.floored(figure, settings.floorOn(LocalDate.parse(claim.date())));
        return floored.add(charge(claim, floored));
    }

    /**
     * The late charge on a claim whose figure is {@code figure}; zero when it is not overdue, has no
     * figure or is a correction.
     */
    BigDecimal charge(ClaimController.Claim claim, BigDecimal figure) {
        BigDecimal none = BigDecimal.ZERO.setScale(2);
        // a correction carries no late charge
        // nor does a claim whose late charge a steward waived, whatever its overdue state
        // nor does a claim a statement binds: its bound due already holds the charge as it was then
        if (figure == null || !Rollup.isOpen(claim) || claim.correction() || claim.waived()
                || Rollup.boundByStatement(claim) || Rollup.deferred(claim, today)) {
            return none;
        }
        // counted from the due-by plus the grace of the claim's grade, when it has one
        LocalDate dueBy = overdueFrom(claim);
        if (!dueBy.isBefore(today)) {
            return none;
        }
        long periods = ChronoUnit.DAYS.between(dueBy, today) / 30;
        // for each full 30 days overdue, the late percent in force on that boundary date of the figure
        // plus the charges before it, each rounded like the claim, and the charges added up
        BigDecimal total = none;
        for (long n = 1; n <= periods; n++) {
            BigDecimal pct = settings.latePctOn(dueBy.plusDays(30 * n));
            if (pct.signum() == 0) {
                continue;
            }
            // compounding: the percent is of the figure plus the charges of the boundaries before it
            total = total.add(figure.add(total).multiply(pct).movePointLeft(2).setScale(2, rounding.modeOf(claim)));
        }
        return total;
    }
}
