package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The late charge on a sheet: an overdue claim (OPEN or PENDING, with its due-by — fixed when it was created — before
 * the sheet's today) gains the late percent in force on its date of its figure for every full 30 days it is
 * overdue, rounded to cents as the claim's {@link Rounding} says. The charge is never bound by a statement — it follows the
 * sheet's today — and settling freezes it into the settled due.
 */
record Late(LocalDate today, DatedSettings settings, Rounding rounding) {

    /** The sheet's today and dated late percents as the store (and this transaction) holds them. */
    static Late of(Connection c, String sheet) throws SQLException {
        return new Late(SheetController.today(c, sheet), DatedSettings.of(c, sheet), Rounding.of(c, sheet));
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
        // the late percent in force on the claim's date
        BigDecimal pct = settings.latePctOn(LocalDate.parse(claim.date()));
        return figure.multiply(pct).multiply(BigDecimal.valueOf(periods)).movePointLeft(2)
                .setScale(2, rounding.modeOf(claim));
    }
}
