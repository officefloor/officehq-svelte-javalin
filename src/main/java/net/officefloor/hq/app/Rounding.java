package net.officefloor.hq.app;

import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * How a claim's live figures (the rate step and the late charge) round to cents: by the sheet's
 * rounding mode (half-up or half-even) in force on the claim's date when one is; with none in force
 * then, a claim dated before the sheet's policy date rounds half up and one dated on or after it
 * rounds half to even. A blank policy date is the sheet's today. A correction rounds by the date of
 * the claim it corrects.
 */
record Rounding(LocalDate policy, Map<String, LocalDate> numbered, DatedSettings settings) {

    /** The sheet's policy date and its numbered claims' dates, as the store (and this transaction) holds them. */
    static Rounding of(Connection c, String sheet) throws SQLException {
        Map<String, LocalDate> numbered = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, number, claim_date FROM claim WHERE sheet_id = ? AND number IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    numbered.put(key(rs.getLong(1), rs.getString(2)), rs.getDate(3).toLocalDate());
                }
            }
        }
        return new Rounding(policyDate(c, sheet), numbered, DatedSettings.of(c, sheet));
    }

    /** The sheet's policy date in force: the one set, else the sheet's today. */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        LocalDate set = storedPolicyDate(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
    }

    /** The policy date set on the sheet; null when blank. */
    static LocalDate storedPolicyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The date a claim rounds by: its own, or for a correction, that of the claim it corrects. */
    LocalDate dateOf(ClaimController.Claim claim) {
        if (claim.correction() && claim.corrects() != null) {
            LocalDate corrected = numbered.get(key(claim.personId(), claim.corrects()));
            if (corrected != null) {
                return corrected;
            }
        }
        return LocalDate.parse(claim.date());
    }

    /** The rounding mode of a claim. */
    RoundingMode modeOf(ClaimController.Claim claim) {
        return modeOn(dateOf(claim));
    }

    /** The rounding mode of a claim rounding by {@code date}. */
    RoundingMode modeOn(LocalDate date) {
        RoundingMode set = settings.roundingOn(date);
        if (set != null) {
            return set;
        }
        return date.isBefore(policy) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
    }

    private static String key(long personId, String number) {
        return personId + ":" + number;
    }
}
