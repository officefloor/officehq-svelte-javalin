package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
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
import java.util.regex.Pattern;

/**
 * A claim's shares: other people on the sheet each holding a percent of its due. A holder's
 * due-total, settled-total and open-total count their part (the claim's amount times their share
 * divided by 100, times the rate of their own grade on the claim's date divided by 100, rounded as
 * the claim rounds; a settled claim's parts stay frozen); the claim's own person's count the due less the parts.
 */
public final class ShareController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private ShareController() {
    }

    /** One holder of a claim's share: the person's id and the share with two decimals. */
    public record Share(long personId, String share) {
    }

    /** Body of a share: the person to share with and the share percent. */
    public record ShareRequest(Long personId, String share) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/shares with body {"personId", "share"}: shares the
     * claim with another person on the sheet and writes CLAIM_SHARED naming the claim, ending
     * with=&lt;person&gt; share=&lt;share&gt;. Returns the claim's shares. Refused (400) for no person or a
     * share not a number with up to two decimals above 0.00; (409) for the claim's own person, a
     * person already holding a share, shares totalling more than 100.00, or a SETTLED, VOID or
     * DELETED claim; (404) for no such claim or person.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ShareRequest req = ctx.bodyAsClass(ShareRequest.class);
        if (req == null || req.personId() == null) {
            throw new BadRequestResponse("choose the person to share the claim with");
        }
        String text = req.share() == null ? "" : req.share().trim();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("a share is a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0) {
            throw new BadRequestResponse("a share must be more than 0.00");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            ClaimController.Claim claim = ClaimController.find(c, sheet, claimId);
            String with = ClaimController.personName(c, sheet, req.personId());
            String status = claim.status();
            if (status.equals("SETTLED") || status.equals("VOID") || status.equals("DELETED")) {
                c.rollback();
                throw new ConflictResponse("a " + status + " claim cannot be shared");
            }
            if (claim.personId() == req.personId()) {
                c.rollback();
                throw new ConflictResponse("a claim cannot be shared with its own person");
            }
            List<Share> shares = of(c, sheet, claimId);
            BigDecimal total = share;
            for (Share s : shares) {
                if (s.personId() == req.personId()) {
                    c.rollback();
                    throw new ConflictResponse(with + " already holds a share of this claim");
                }
                total = total.add(new BigDecimal(s.share()));
            }
            if (total.compareTo(HUNDRED) > 0) {
                c.rollback();
                throw new ConflictResponse("a claim's shares cannot total more than 100.00");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_share (sheet_id, claim_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setLong(3, req.personId());
                ps.setBigDecimal(4, share);
                ps.executeUpdate();
            }
            String[] fields = ClaimController.claimFields(c, sheet, claimId);
            fields = java.util.Arrays.copyOf(fields, fields.length + 4);
            fields[fields.length - 4] = "with";
            fields[fields.length - 3] = with;
            fields[fields.length - 2] = "share";
            fields[fields.length - 1] = share.toPlainString();
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_SHARED", sheet, user, fields));
            ctx.json(of(c, sheet, claimId));
        }
    }

    /** A holder's part of a due: the due times the share divided by 100, rounded half to even. */
    public static BigDecimal part(BigDecimal due, String share) {
        return due.multiply(new BigDecimal(share)).divide(HUNDRED.setScale(0), 2, RoundingMode.HALF_EVEN);
    }

    /**
     * A holder's part of a claim whose due is {@code due}: a settled (or void) claim's parts stay
     * frozen, its fixed due times the share divided by 100; otherwise the claim's amount times the
     * share divided by 100, times the rate of the holder's own grade in force on the claim's date
     * divided by 100, rounded as the claim rounds. Null when the holder's grade has no rate then
     * (the part counts as 0.00).
     */
    static BigDecimal part(Connection c, String sheet, ClaimController.Claim claim, BigDecimal due, Share s)
            throws SQLException {
        if ((claim.status().equals("SETTLED") || claim.status().equals("VOID")) && claim.settledDue() != null) {
            return part(due, s.share());
        }
        BigDecimal rate = RateController.forClaim(c, sheet, s.personId(), java.time.LocalDate.parse(claim.date()),
                claim.added());
        if (rate == null) {
            return null;
        }
        return new BigDecimal(claim.amount()).multiply(new BigDecimal(s.share())).multiply(rate)
                .movePointLeft(4).setScale(2, ClaimController.rounding(c, sheet, claim));
    }

    /** One claim's shares, in the order they were given. */
    static List<Share> of(Connection c, String sheet, long claimId) throws SQLException {
        return bySheet(c, sheet).getOrDefault(claimId, List.of());
    }

    /** Every claim's shares on a sheet, by claim id, each in the order they were given. */
    public static Map<Long, List<Share>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Share>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, person_id, share FROM claim_share WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Share(rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }
}
