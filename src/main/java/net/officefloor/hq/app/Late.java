package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The late charge on a sheet: an overdue claim (OPEN or PENDING, with its due-by — fixed when it was created — before
 * the sheet's today) gains, for every full 30 days it is overdue, the late percent in force on that boundary date (its
 * due-by plus 30, 60, 90 ... days) of its figure, each rounded to cents as the claim's {@link Rounding} says, the
 * charges added up. The charge is never bound by a statement — it follows the
 * sheet's today — and settling freezes it into the settled due.
 */
record Late(LocalDate today, DatedSettings settings, Rounding rounding) {

    /** The sheet's today and dated late percents as the store (and this transaction) holds them. */
    static Late of(Connection c, String sheet) throws SQLException {
        return new Late(SheetController.today(c, sheet), DatedSettings.of(c, sheet), Rounding.of(c, sheet));
    }

    /**
     * A live (unsettled) claim's due from its figure (its rate figure, or the one a statement bound):
     * the greater of the floor in force on the claim's date and the figure plus its late charge; a
     * correction is its figure alone (no floor, no charge). Null when it has no figure.
     */
    BigDecimal liveDue(ClaimController.Claim claim, BigDecimal figure) {
        if (figure == null) {
            return null;
        }
        if (claim.correction()) {
            return figure;
        }
        return ClaimController.floored(figure.add(charge(claim, figure)),
                settings.floorOn(LocalDate.parse(claim.date())));
    }

    /**
     * The late charge on a claim whose figure is {@code figure}; zero when it is not overdue, has no
     * figure or is a correction.
     */
    BigDecimal charge(ClaimController.Claim claim, BigDecimal figure) {
        BigDecimal none = BigDecimal.ZERO.setScale(2);
        // a correction carries no late charge
        if (figure == null || !Rollup.isOpen(claim) || claim.correction() || Rollup.deferred(claim, today)) {
            return none;
        }
        LocalDate dueBy = LocalDate.parse(claim.dueBy());
        if (!dueBy.isBefore(today)) {
            return none;
        }
        long periods = ChronoUnit.DAYS.between(dueBy, today) / 30;
        // for each full 30 days overdue, the late percent in force on that boundary date of the figure,
        // each rounded like the claim, and the charges added up
        BigDecimal total = none;
        for (long n = 1; n <= periods; n++) {
            BigDecimal pct = settings.latePctOn(dueBy.plusDays(30 * n));
            if (pct.signum() == 0) {
                continue;
            }
            total = total.add(figure.multiply(pct).movePointLeft(2).setScale(2, rounding.modeOf(claim)));
        }
        return total;
    }
}
