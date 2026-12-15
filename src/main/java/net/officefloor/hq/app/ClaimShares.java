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
 * part of a claim's due is the due times their share divided by 100, rounded half to even to two
 * decimals; the claim's own person keeps the due less the holders' parts.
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

    /** A holder's part of a due: the due times the share divided by 100, rounded half to even. */
    static BigDecimal part(BigDecimal due, BigDecimal share) {
        return due.multiply(share).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_EVEN);
    }
}
