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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A claim's shares: other people on the sheet each holding a percent of the claim (two decimals,
 * more than 0.00), the claim's shares totalling at most 100.00. Each holder's due-total (and their
 * settled-total or open-total, by the claim's status) counts their part of the claim: the claim's
 * amount times their share divided by 100, times the rate of the holder's own grade in force on the
 * claim's date divided by 100, rounded like the claim (0.00 when their grade has no rate); a settled
 * claim keeps its parts as frozen (its frozen due times the share divided by 100, rounded half to
 * even). The claim's own person counts the due less the holders' parts. Shown on the claim as {@code <name> <share>}, in the order added.
 */
public final class ClaimShares {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    /** A claim cannot be shared in these statuses. */
    private static final Set<String> CLOSED = Set.of("SETTLED", "VOID", "DELETED");

    private ClaimShares() {
    }

    public record ShareForm(Long personId, String share) {
    }

    /** One holder of a claim: the person and their share percent (two decimals). */
    public record Share(long personId, String share) {
    }

    /** A share added: the claim's shares now. */
    public record ShareResult(List<Share> shares) {
    }

    /** Every claim's shares on the sheet, in the order added, by claim id (a claim with none is left out). */
    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(bySheet(c, sheet));
        }
    }

    /** Every claim's shares on the sheet, in the order added, by claim id. */
    static Map<Long, List<Share>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Share>> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, person_id, share FROM claim_share WHERE sheet_id = ? ORDER BY seq")) {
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

    /** A holder's part of a claim's due: the due times the share divided by 100, rounded half to even. */
    static BigDecimal part(BigDecimal due, String share) {
        return due.multiply(new BigDecimal(share)).divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
    }

    /**
     * A holder's part of a live (not settled) claim: the claim's amount times the share divided by 100,
     * times the rate of the holder's own grade in force on the claim's date divided by 100, rounded like
     * the claim; null (counted as 0.00, leaving the holder's due-total as it is) when the holder's
     * grade has no rate.
     */
    static BigDecimal holderPart(Connection c, String sheet, ClaimController.Claim claim,
            List<PersonGrades.GradeFrom> holderGrades, String share) throws SQLException {
        java.time.LocalDate date = java.time.LocalDate.parse(claim.date());
        String grade = PersonGrades.on(holderGrades, date);
        BigDecimal rate = grade == null ? null
                : RateController.rateFor(c, sheet, grade, date, ClaimController.seqOf(c, claim));
        if (rate == null) {
            return null;
        }
        return new BigDecimal(claim.amount()).multiply(new BigDecimal(share)).multiply(rate)
                .divide(new BigDecimal("10000"), 2, ClaimController.rounding(c, sheet, claim));
    }

    /**
     * Share a claim with a person on the sheet at a share percent, written as CLAIM_SHARED naming the
     * claim, ending {@code with=<person> share=<share>}. Refused (400) for no person or a share that is
     * not a number with up to two decimals more than 0.00, (404) for no such claim or person, (409) for
     * the claim's own person, a person already holding a share, shares that would total more than
     * 100.00, or a SETTLED, VOID or DELETED claim.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        ShareForm form = ctx.bodyAsClass(ShareForm.class);
        if (form == null || form.personId() == null) {
            throw new BadRequestResponse("Choose the person to share the claim with");
        }
        String text = form.share() == null ? "" : form.share().trim();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("A share is a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0) {
            throw new BadRequestResponse("A share is more than 0.00");
        }
        long holder = form.personId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            long owner;
            String status;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, status FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    owner = rs.getLong(1);
                    status = rs.getString(2);
                }
            }
            String holderName = personName(c, sheet, holder);
            if (CLOSED.contains(status)) {
                throw new ConflictResponse("A SETTLED, VOID or DELETED claim cannot be shared");
            }
            if (holder == owner) {
                throw new ConflictResponse("A claim cannot be shared with its own person");
            }
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (Share s : bySheet(c, sheet).getOrDefault(id, List.of())) {
                if (s.personId() == holder) {
                    throw new ConflictResponse("The person already holds a share of the claim");
                }
                total = total.add(new BigDecimal(s.share()));
            }
            if (total.add(share).compareTo(HUNDRED) > 0) {
                throw new ConflictResponse("A claim's shares total at most 100.00");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_share (sheet_id, claim_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setLong(3, holder);
                ps.setBigDecimal(4, share);
                ps.executeUpdate();
            }
            ClaimController.Claim claim = ClaimController.one(c, sheet, id);
            List<String> fields = new ArrayList<>();
            fields.add("person=" + personName(c, sheet, owner));
            fields.add("amount=" + claim.amount());
            fields.add("date=" + claim.date());
            if (claim.number() != null) {
                fields.add("number=" + claim.number());
            }
            fields.add("with=" + holderName);
            fields.add("share=" + share.toPlainString());
            Audit.change("CLAIM_SHARED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            ctx.json(new ShareResult(bySheet(c, sheet).getOrDefault(id, List.of())));
        });
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                return rs.getString(1);
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
