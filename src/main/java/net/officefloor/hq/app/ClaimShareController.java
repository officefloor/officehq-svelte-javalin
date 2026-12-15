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
 * A claim's shares: other people on the sheet who each hold a percent (two decimals, more than 0.00) of the claim's
 * due. A holder's due-total counts their part: the claim's amount times their share divided by 100, times the rate of
 * the holder's own grade in force on the claim's date divided by 100, rounded like the claim (0.00 when that grade has
 * no rate); a SETTLED claim's parts stay frozen, its settled due times each share divided by 100 rounded half to even.
 * The claim's own person's due-total counts the claim's due less the holders' parts. The claim's own person, a person
 * already holding a share, or shares totalling more than 100.00 are refused, as is a SETTLED, VOID or DELETED claim.
 */
public final class ClaimShareController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private ClaimShareController() {
    }

    /** A share as the screen shows it: on which claim, who holds it and their share (two decimals). */
    record Share(long id, long claimId, long personId, String share) {
    }

    /** A share asked for: who asks, on which sheet, the holder's person id and the share as typed. */
    record AddShare(String sheet, String user, Long personId, String share) {
    }

    /** GET /api/sheets/{sheet}/claim-shares -> every share on the sheet's claims, oldest first. */
    public static void list(Context ctx) throws SQLException {
        List<Share> shares = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT s.id, s.claim_id, s.person_id, s.share FROM claim_share s JOIN claim c ON c.id = s.claim_id"
                                + " WHERE c.sheet_id = ? ORDER BY s.id")) {
            ps.setString(1, ctx.pathParam("sheet"));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    shares.add(new Share(rs.getLong(1), rs.getLong(2), rs.getLong(3), ClaimController.money(rs.getBigDecimal(4))));
                }
            }
        }
        ctx.json(shares);
    }

    /** Every share on the sheet's claims, by claim id: holder person id to share, oldest first. */
    static Map<Long, Map<Long, BigDecimal>> ofSheet(Connection c, String sheet) throws SQLException {
        Map<Long, Map<Long, BigDecimal>> shares = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.claim_id, s.person_id, s.share FROM claim_share s JOIN claim c ON c.id = s.claim_id"
                        + " WHERE c.sheet_id = ? ORDER BY s.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    shares.computeIfAbsent(rs.getLong(1), k -> new java.util.LinkedHashMap<>()).put(rs.getLong(2), rs.getBigDecimal(3));
                }
            }
        }
        return shares;
    }

    /** A holder's part of a claim's due: the due times the share divided by 100, rounded half to even to two decimals. */
    static BigDecimal part(BigDecimal due, BigDecimal share) {
        return due.multiply(share).movePointLeft(2).setScale(2, RoundingMode.HALF_EVEN);
    }

    /**
     * A holder's part of a live claim: the claim's amount times their share divided by 100, times the rate of the
     * holder's own grade in force on the claim's date divided by 100, rounded like the claim; null when that grade
     * has no rate (the part is then 0.00).
     */
    static BigDecimal part(List<Rollup.Rate> rates, String holderGrade, java.time.LocalDate date, BigDecimal amount,
            BigDecimal share, RoundingMode mode, long claimId) {
        return Rollup.dueOn(rates, holderGrade, date, amount.multiply(share).movePointLeft(2), mode, claimId);
    }

    /**
     * POST /api/claims/{id}/shares {sheet, user, personId, share} -> the share. A refusal (400, 404, 409) writes
     * nothing.
     */
    public static void add(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        AddShare body = ctx.bodyAsClass(AddShare.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String shareText = trimmed(body.share());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (body.personId() == null) {
            throw new BadRequestResponse("Choose a person to share the claim with");
        }
        if (!SHARE.matcher(shareText).matches()) {
            throw new BadRequestResponse("The share must be a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(shareText).setScale(2);
        if (share.signum() <= 0) {
            throw new BadRequestResponse("The share must be more than 0.00");
        }
        long holder = body.personId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet);
                String personName;
                long owner;
                String amount;
                String date;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, c.status, c.claim_date, c.claim_number, c.amount, c.person_id FROM claim c"
                                + " JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim on this sheet");
                        }
                        personName = rs.getString(1);
                        String status = rs.getString(2);
                        date = rs.getDate(3).toLocalDate().toString();
                        number = rs.getString(4);
                        amount = ClaimController.money(rs.getBigDecimal(5));
                        owner = rs.getLong(6);
                        if (List.of("SETTLED", "VOID", "DELETED").contains(status)) {
                            throw new ConflictResponse("A " + status + " claim cannot be shared");
                        }
                    }
                }
                String holderName;
                try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, holder);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person on this sheet");
                        }
                        holderName = rs.getString(1);
                    }
                }
                if (holder == owner) {
                    throw new ConflictResponse("A claim cannot be shared with its own person");
                }
                BigDecimal total = BigDecimal.ZERO.setScale(2);
                try (PreparedStatement ps = c.prepareStatement("SELECT person_id, share FROM claim_share WHERE claim_id = ?")) {
                    ps.setLong(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (rs.getLong(1) == holder) {
                                throw new ConflictResponse(holderName + " already holds a share of the claim");
                            }
                            total = total.add(rs.getBigDecimal(2));
                        }
                    }
                }
                if (total.add(share).compareTo(HUNDRED) > 0) {
                    throw new ConflictResponse("The shares would total more than 100.00");
                }
                long shareId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_share (claim_id, person_id, share) VALUES (?, ?, ?)",
                        PreparedStatement.RETURN_GENERATED_KEYS)) {
                    ps.setLong(1, id);
                    ps.setLong(2, holder);
                    ps.setBigDecimal(3, share);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        shareId = keys.getLong(1);
                    }
                }
                String shown = ClaimController.money(share);
                Audit.record("CLAIM_SHARED sheet=" + sheet + " by=" + user + " person=" + personName
                        + " amount=" + amount + " date=" + date + (number == null ? "" : " number=" + number)
                        + " with=" + holderName + " share=" + shown);
                rollup.audit(c, sheet, user);
                c.commit();
                ctx.json(new Share(shareId, id, holder, shown));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Drop every share whose holder is now the claim's own person (after a claim changes person). */
    static void dropOwnShares(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_share s WHERE s.person_id = (SELECT c.person_id FROM claim c WHERE c.id = s.claim_id)")) {
            ps.executeUpdate();
        }
    }

    /** Person {@code from} merges into {@code into}: their shares pass to the other, unless the other holds one already. */
    static void merge(Connection c, long from, long into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_share s WHERE s.person_id = ? AND EXISTS (SELECT 1 FROM claim_share o"
                        + " WHERE o.claim_id = s.claim_id AND o.person_id = ?)")) {
            ps.setLong(1, from);
            ps.setLong(2, into);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim_share SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, into);
            ps.setLong(2, from);
            ps.executeUpdate();
        }
        dropOwnShares(c);
    }

    /** Person {@code id} leaves the sheet: the shares they hold, and those on their claims, go. */
    static void dropPerson(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_share WHERE person_id = ? OR claim_id IN (SELECT id FROM claim WHERE person_id = ?)")) {
            ps.setLong(1, id);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
