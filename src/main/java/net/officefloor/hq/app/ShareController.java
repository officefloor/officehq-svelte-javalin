package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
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
 * A claim shared with other people of its sheet. Each holder holds a share (two decimals, more than
 * 0.00) of the claim: their part is the claim's amount times their share divided by 100, times the
 * rate of the holder's own grade in force on the claim's date divided by 100, rounded like the claim
 * (0.00 when their grade has no rate; a settled claim keeps its parts as frozen, see
 * {@link #part(Connection, String, ClaimController.Claim, BigDecimal, Share)}), and counts in their due-total (and settled-total or open-total) while
 * the claim counts; the claim's own person counts the due less the holders' parts. A claim's shares
 * add up to at most 100.00; neither its own person nor a person already holding a share may be
 * given one, and a SETTLED, VOID or DELETED claim cannot be shared.
 */
public final class ShareController {

    private static final Pattern SHARE = Pattern.compile("^(\\d{1,3}(\\.\\d{1,2})?|\\.\\d{1,2})$");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private ShareController() {
    }

    /** One holder's share of a claim. */
    public record Share(long claimId, long personId, String share) {
    }

    public record ShareRequest(Long personId, String share) {
    }

    /** GET /api/sheets/{id}/shares — every share on the sheet, in the order shared. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(sharesInOrder(c, sheet));
        }
    }

    /** The sheet's shares in the order they were made. */
    private static List<Share> sharesInOrder(Connection c, String sheet) throws SQLException {
        List<Share> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, person_id, share FROM claim_share WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Share(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }

    /** The sheet's shares by claim id, each claim's in the order they were made. */
    static Map<Long, List<Share>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Share>> out = new HashMap<>();
        for (Share s : sharesInOrder(c, sheet)) {
            out.computeIfAbsent(s.claimId(), k -> new ArrayList<>()).add(s);
        }
        return out;
    }

    /** A holder's part of a due: the due times the share divided by 100, rounded half to even. */
    static BigDecimal part(BigDecimal due, String share) {
        return due.multiply(new BigDecimal(share)).divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
    }

    /**
     * A holder's part of a counting claim whose figure is {@code figure}. A settled claim (its due
     * frozen) keeps its parts as frozen: the frozen due times the share divided by 100, rounded half
     * to even. Otherwise the part is worked out per holder: the claim's amount times the share
     * divided by 100, times the rate of the holder's own grade in force on the claim's date (as
     * {@link RateController#pctFor}) divided by 100, rounded like the claim; null when their grade
     * has no rate (the part counts as 0.00 and is not a figure: it does not keep a due-total from n/a).
     */
    static BigDecimal part(Connection c, String sheet, ClaimController.Claim claim, BigDecimal figure, Share share)
            throws SQLException {
        if (claim.due() != null) {
            return part(figure, share.share());
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + PersonController.gradeOnSql("c.claim_date") + ", c.amount, c.claim_date, c.added_seq,"
                        + " COALESCE((SELECT k.claim_date FROM claim k WHERE k.sheet_id = c.sheet_id"
                        + " AND k.person_id = c.person_id AND k.number = c.corrects LIMIT 1), c.claim_date),"
                        + " COALESCE(s.policy_date, s.today)"
                        + " FROM claim c JOIN sheet s ON s.id = c.sheet_id JOIN person p ON p.id = ?"
                        + " WHERE c.id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, share.personId());
            ps.setLong(2, claim.id());
            ps.setString(3, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String grade = rs.getString(1);
                BigDecimal pct = grade == null ? null
                        : RateController.pctFor(c, sheet, grade, rs.getDate(3).toLocalDate(), rs.getLong(4));
                if (pct == null) {
                    return null;
                }
                java.time.LocalDate roundingDate = rs.getDate(5).toLocalDate();
                String mode = SettingsController.valueOn(c, sheet, "rounding", roundingDate);
                RoundingMode rounding = ClaimController.rounding(roundingDate, rs.getDate(6).toLocalDate(),
                        mode == null ? null : "half-up".equals(mode) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN);
                return rs.getBigDecimal(2).multiply(new BigDecimal(share.share())).movePointLeft(2)
                        .multiply(pct).movePointLeft(2).setScale(2, rounding);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/shares — shares the claim with a person of the sheet.
     * Refused (and nothing written) for the claim's own person, a person already holding a share, a
     * share that is not more than 0.00 with up to two decimals, shares that would add up to more than
     * 100.00, and a SETTLED, VOID or DELETED claim. Answers with the sheet's shares.
     */
    public static void share(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        ShareRequest req = ctx.bodyAsClass(ShareRequest.class);
        if (req.personId() == null) {
            throw new BadRequestResponse("Choose the person to share the claim with.");
        }
        String raw = req.share() == null ? "" : req.share().trim();
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Enter the share.");
        }
        if (!SHARE.matcher(raw).matches()) {
            throw new BadRequestResponse("Enter the share with up to two decimals.");
        }
        BigDecimal share = new BigDecimal(raw).setScale(2);
        if (share.signum() <= 0) {
            throw new BadRequestResponse("The share must be more than 0.00.");
        }
        if (share.compareTo(HUNDRED) > 0) {
            throw new ConflictResponse("The claim's shares cannot add up to more than 100.00.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                long ownerId;
                String status;
                BigDecimal amount;
                java.time.LocalDate claimDate;
                String note;
                String corrects;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, status, amount, claim_date, note, corrects FROM claim"
                                + " WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        ownerId = rs.getLong(1);
                        status = rs.getString(2);
                        amount = rs.getBigDecimal(3);
                        claimDate = rs.getDate(4).toLocalDate();
                        note = rs.getString(5);
                        corrects = rs.getString(6);
                    }
                }
                if ("SETTLED".equals(status) || "VOID".equals(status) || "DELETED".equals(status)) {
                    throw new ConflictResponse("A settled, void or deleted claim cannot be shared.");
                }
                String owner = nameOf(c, sheet, ownerId);
                String holder = nameOf(c, sheet, req.personId());
                if (req.personId() == ownerId) {
                    throw new ConflictResponse("A claim cannot be shared with its own person.");
                }
                BigDecimal total = BigDecimal.ZERO.setScale(2);
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, share FROM claim_share WHERE claim_id = ?")) {
                    ps.setLong(1, claimId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (rs.getLong(1) == req.personId()) {
                                throw new ConflictResponse(holder + " already holds a share of the claim.");
                            }
                            total = total.add(rs.getBigDecimal(2));
                        }
                    }
                }
                if (total.add(share).compareTo(HUNDRED) > 0) {
                    throw new ConflictResponse("The claim's shares cannot add up to more than 100.00.");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_share (sheet_id, claim_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setLong(3, req.personId());
                    ps.setBigDecimal(4, share);
                    ps.executeUpdate();
                }
                List<Share> out = sharesInOrder(c, sheet);
                c.commit();
                ClaimController.audit("CLAIM_SHARED", sheet, user, owner,
                        new ClaimController.Valid(amount, claimDate, note, corrects), null,
                        "with=" + holder, "share=" + share.toPlainString());
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static String nameOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }
}
