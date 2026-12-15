package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The shares of a sheet's claims held by other people (see {@code V99__claim_share.sql}): each holder's
 * part of a claim is the claim's amount times their share divided by 100, times the rate of the
 * holder's own grade in force on the claim's date divided by 100, rounded like the claim (0.00 when
 * their grade has no rate); a SETTLED claim keeps its parts frozen: its frozen due times the share
 * divided by 100, rounded half to even. The claim's own person keeps the due less the holders' parts.
 */
final class ClaimShares {

    private ClaimShares() {
    }

    /** A share of a claim: its holder and the share percent. */
    record Held(long personId, BigDecimal share) {
    }

    /** The sheet's claims' shares by claim id, each claim's in the order they were added. */
    static Map<Long, List<Held>> of(Connection c, String sheet) throws SQLException {
        Map<Long, List<Held>> shares = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, person_id, share FROM claim_share WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    shares.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Held(rs.getLong(2), rs.getBigDecimal(3)));
                }
            }
        }
        return shares;
    }

    /**
     * A holder's part of a live claim: the amount times the share / 100 times the rate of the holder's
     * grade in force on the claim's date (as it applies to the claim) / 100, rounded by mode; null when
     * that grade has no rate.
     */
    static BigDecimal part(RateController.Chain rates, String holderGrade, BigDecimal amount, BigDecimal share,
            java.time.LocalDate date, long added, RoundingMode mode) {
        BigDecimal rate = holderGrade == null ? null : rates.on(holderGrade, date, added);
        return rate == null ? null
                : amount.multiply(share).multiply(rate).divide(BigDecimal.valueOf(10_000), 2, mode);
    }

    /** A holder's frozen part of a SETTLED claim's due: the due times the share divided by 100, rounded half to even. */
    static BigDecimal part(BigDecimal due, BigDecimal share) {
        return due.multiply(share).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_EVEN);
    }
}
