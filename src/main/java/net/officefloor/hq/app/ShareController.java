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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A claim shared with other people on its sheet. Each holder holds a share (a percent, two decimals,
 * more than 0.00) of the claim: their part is the claim's amount times their share divided by 100,
 * times the rate of their own grade in force on the claim's date divided by 100, rounded like the
 * claim (0.00 when their grade has no rate); a SETTLED claim keeps its parts frozen (its settled due
 * times the share divided by 100, rounded half to even). A part counts in their due-, settled- and open-totals; the claim's own person
 * counts the claim's due less the holders' parts. The shares of a claim add up to at most 100.00.
 */
public final class ShareController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    /** A claim of these statuses cannot be shared. */
    private static final Set<String> FINAL = Set.of("SETTLED", "VOID", "DELETED");

    private ShareController() {
    }

    /** A holder of a share of a claim: the person and their share (two decimals). */
    public record Share(long personId, String share) {
    }

    public record ShareInput(Long personId, String share) {
    }

    /** Every claim's shares on the sheet, by claim id, each in the order they were given. */
    static Map<Long, List<Share>> sharesOf(Connection c, String sheet) throws SQLException {
        Map<Long, List<Share>> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, person_id, share_pct FROM claim_share WHERE sheet_id = ? ORDER BY id")) {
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

    /** A holder's part of a claim's figure: the figure times the share divided by 100, rounded half to even. */
    static BigDecimal part(BigDecimal figure, BigDecimal share) {
        return figure.multiply(share).divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
    }

    /**
     * A holder's part of a live claim: the claim's amount times the share divided by 100, times the
     * rate of the holder's grade on the claim's date divided by 100, rounded like the claim; null when
     * their grade has no rate (a part of 0.00).
     */
    static BigDecimal holderPart(BigDecimal amount, BigDecimal share, BigDecimal rate, RoundingMode mode) {
        if (rate == null) {
            return null;
        }
        return amount.multiply(share).multiply(rate).movePointLeft(4).setScale(2, mode);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/share — gives another person on the sheet a share of the
     * claim: CLAIM_SHARED is audited naming the claim, then {@code with=<person> share=<share>}.
     * Refused (400/404/409) before anything is written: a share not more than 0.00, the claim's own
     * person, a person already holding a share, shares totalling more than 100.00, or a SETTLED, VOID
     * or DELETED claim.
     */
    public static void share(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        ShareInput body = ctx.bodyAsClass(ShareInput.class);
        String raw = body.share() == null ? "" : body.share().trim();
        if (body.personId() == null || !SHARE.matcher(raw).matches()) {
            throw new BadRequestResponse("A person and a share (up to two decimals) are required");
        }
        BigDecimal share = new BigDecimal(raw).setScale(2);
        if (share.signum() <= 0) {
            throw new BadRequestResponse("A share must be more than 0.00");
        }
        ClaimController.Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            ClaimController.Stored stored = ClaimController.stored(c, sheet, claimId);
            ClaimController.Claim was = stored.claim();
            if (FINAL.contains(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be shared");
            }
            long holder = body.personId();
            if (holder == was.personId()) {
                throw new ConflictResponse("The claim's own person cannot hold a share of it");
            }
            String name = holderName(c, sheet, holder);
            BigDecimal total = share;
            for (Share s : sharesOf(c, sheet).getOrDefault(claimId, List.of())) {
                if (s.personId() == holder) {
                    throw new ConflictResponse(name + " already holds a share of the claim");
                }
                total = total.add(new BigDecimal(s.share()));
            }
            if (total.compareTo(HUNDRED) > 0) {
                throw new ConflictResponse("The claim's shares would total more than 100.00");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_share (sheet_id, claim_id, person_id, share_pct) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setLong(3, holder);
                ps.setBigDecimal(4, share);
                ps.executeUpdate();
            }
            ClaimController.auditWith("CLAIM_SHARED", sheet, by, stored.person(), was, was.number(),
                    "with=" + name, "share=" + share.toPlainString());
            before.audit(c, by);
            return ClaimController.withLog(c, sheet, was);
        });
        ctx.json(saved);
    }

    /** The name of a person on the sheet (not merged or transferred away); 404 when there is none. */
    private static String holderName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE id = ? AND sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }
}
