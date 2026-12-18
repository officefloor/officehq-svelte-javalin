package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Set;

/** The app's rules, opened to the Java schema migrations under {@code db.migration}. */
public final class Migrations {

    private Migrations() {
    }

    /** The sheet's holidays. */
    public static Set<LocalDate> holidays(Connection c, String sheet) {
        try {
            return HolidayController.holidays(c, sheet);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A claim's due-by: the terms-th business day after its date, with the terms in force for its person on it. */
    public static LocalDate dueBy(Connection c, String sheet, long personId, LocalDate date, Set<LocalDate> holidays)
            throws SQLException {
        return dueBy(c, sheet, personId, date, date, holidays);
    }

    /**
     * A claim's due-by: the terms-th business day after its date, with the terms in force for its person
     * on the day it was created.
     */
    public static LocalDate dueBy(Connection c, String sheet, long personId, LocalDate date, LocalDate created,
            Set<LocalDate> holidays) throws SQLException {
        return HolidayController.businessDaysAfter(holidays, date, SettingsController.termsOn(c, sheet, personId, created));
    }
}
