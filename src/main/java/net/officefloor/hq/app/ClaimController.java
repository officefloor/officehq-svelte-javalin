package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A person's claims: an amount (0.00 or more, up to two decimals), a date, a note and a status.
 * A claim starts as DRAFT; it can be opened (OPEN) and then settled (SETTLED); a DRAFT or OPEN claim
 * can be voided (VOID). SETTLED and VOID are final. Only a DRAFT can be edited; a voided claim keeps
 * its number.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");

    /** A status change: the statuses it may start from, the status it leads to and its audit event. */
    private record Transition(Set<String> from, String to, String event) {
    }

    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "open", new Transition(Set.of("DRAFT"), "OPEN", "CLAIM_OPENED"),
            "settle", new Transition(Set.of("OPEN"), "SETTLED", "CLAIM_SETTLED"),
            "void", new Transition(Set.of("DRAFT", "OPEN"), "VOID", "CLAIM_VOIDED"));

    private ClaimController() {
    }

    public record ClaimInput(String amount, String date, String note) {
    }

    /**
     * A claim as sent to the screen; {@code amount} is a string with two decimals. {@code settledDue}
     * is the due fixed when the claim was settled (two decimals), or null when it has none.
     * {@code stated} tells whether the person's last statement bound the claim, and {@code statedDue}
     * is the figure it was bound to (null when it had none).
     */
    public record Claim(long id, long personId, String amount, String date, String note, String status,
            Integer number, String settledDue, String openedBy, boolean stated, String statedDue) {
    }

    record Valid(BigDecimal amount, LocalDate date, String note) {
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Claim> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT " + COLUMNS + " FROM claim WHERE sheet_id = ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(row(rs));
                }
            }
        }
        ctx.json(out);
    }

    /** The columns {@link #row} reads, in order. */
    static final String COLUMNS =
            "id, person_id, amount, claim_date, note, status, claim_number, settled_due, opened_by, stated, stated_due";

    /** A claim from a row selected with {@link #COLUMNS}. */
    static Claim row(ResultSet rs) throws SQLException {
        return new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                rs.getObject(7, Integer.class), money(rs.getBigDecimal(8)), rs.getString(9), rs.getBoolean(10),
                money(rs.getBigDecimal(11)));
    }

    /** POST /api/sheets/{id}/people/{personId}/claims — adds a claim; a blank date is the sheet's today. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        ClaimInput body = ctx.bodyAsClass(ClaimInput.class);
        Claim added = Database.transaction(c -> insert(c, sheet, by, personId, body));
        ctx.status(201).json(added);
    }

    /**
     * Adds a DRAFT claim for the person inside the caller's transaction, writing its audit lines; a
     * blank date is the sheet's today. Refused (400/404/409) before anything is written.
     */
    static Claim insert(Connection c, String sheet, String by, long personId, ClaimInput body) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Valid in = check(c, sheet, body);
        String person = personName(c, sheet, personId);
        PersonController.requireNotRetiredOn(c, sheet, personId, in.date());
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, in.amount());
            ps.setDate(4, Date.valueOf(in.date()));
            ps.setString(5, in.note());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                Claim claim = claim(keys.getLong(1), personId, in, "DRAFT", null, null, null, false, null);
                audit("CLAIM_ADDED", sheet, by, person, claim);
                before.audit(c, by);
                return claim;
            }
        }
    }

    /**
     * Applies every rule a new claim's values must meet — a valid amount and date, not in a closed
     * period — and refuses (400/409) when they do not; writes nothing.
     */
    static Valid check(Connection c, String sheet, ClaimInput body) throws SQLException {
        Valid in = valid(body, SheetController.today(c, sheet));
        PeriodController.requireOpen(c, sheet, in.date());
        return in;
    }

    /** POST /api/sheets/{id}/claims/{claimId} — saves a claim's amount, date and note. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        ClaimInput body = ctx.bodyAsClass(ClaimInput.class);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Valid in = valid(body, SheetController.today(c, sheet));
            Stored stored = stored(c, sheet, claimId);
            // Only a DRAFT can be edited; to change an open claim, void it and add a new one.
            if (!"DRAFT".equals(stored.claim().status())) {
                throw new ConflictResponse("A " + stored.claim().status() + " claim cannot be edited");
            }
            PeriodController.requireOpen(c, sheet, LocalDate.parse(stored.claim().date()));
            PeriodController.requireOpen(c, sheet, in.date());
            PersonController.requireNotRetiredOn(c, sheet, stored.claim().personId(), in.date());
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, in.amount());
                ps.setDate(2, Date.valueOf(in.date()));
                ps.setString(3, in.note());
                ps.setLong(4, claimId);
                ps.setString(5, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            Claim claim = claim(claimId, stored.claim().personId(), in, stored.claim().status(), stored.claim().number(),
                    stored.claim().settledDue(), stored.claim().openedBy(), stored.claim().stated(),
                    stored.claim().statedDue());
            audit("CLAIM_EDITED", sheet, by, stored.person(), claim);
            before.audit(c, by);
            return claim;
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} — changes a claim's status: {@code open},
     * {@code settle} or {@code void}. A change its current status does not allow is refused (409).
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("No such action");
        }
        String by = SessionController.user(ctx);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            PeriodController.requireOpen(c, sheet, LocalDate.parse(was.date()));
            if (!t.from().contains(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be changed to " + t.to());
            }
            // Four eyes: the user who opened a claim cannot settle it.
            if ("SETTLED".equals(t.to()) && by.equals(was.openedBy())) {
                throw new ConflictResponse("The user who opened a claim cannot settle it");
            }
            String openedBy = "OPEN".equals(t.to()) ? by : was.openedBy();
            // Opening gives the sheet's next number; voiding and settling keep it (never reused).
            Integer number = "OPEN".equals(t.to()) ? Integer.valueOf(nextNumber(c, sheet)) : was.number();
            // Settling fixes the due at the rate its person's grade has on the claim's date (at least
            // the sheet's floor); none when
            // there is no such rate. A claim bound by a statement keeps the figure it was bound to.
            // Settling freezes in the late charge the claim has on the sheet's today.
            BigDecimal settledDue = !"SETTLED".equals(t.to()) ? null
                    : Late.of(c, sheet).withCharge(was.stated() && was.statedDue() != null
                            ? new BigDecimal(was.statedDue())
                            : floored(due(new BigDecimal(was.amount()),
                                    rateOn(c, sheet, was.personId(), LocalDate.parse(was.date()))),
                                    SettingController.floor(c, sheet)),
                            was.status(), LocalDate.parse(was.date()));
            // A clerk settles only a claim whose due is at or below the sheet's clerk limit (a due of
            // n/a is within any limit); a steward settles anything.
            if ("SETTLED".equals(t.to()) && settledDue != null
                    && !RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                BigDecimal limit = SettingController.clerkLimit(c, sheet);
                if (limit != null && settledDue.compareTo(limit) > 0) {
                    throw new ConflictResponse("A clerk cannot settle a claim whose due is above the clerk limit of "
                            + limit.toPlainString());
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ?, claim_number = ?, settled_due = ?, opened_by = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setString(1, t.to());
                ps.setObject(2, number);
                ps.setBigDecimal(3, settledDue);
                ps.setString(4, openedBy);
                ps.setLong(5, claimId);
                ps.setString(6, sheet);
                ps.setString(7, was.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            Claim claim = new Claim(was.id(), was.personId(), was.amount(), was.date(), was.note(), t.to(), number,
                    money(settledDue), openedBy, was.stated(), was.statedDue());
            // A numbered claim's audit line carries its number; a settled one ends with its due.
            Integer auditNumber = number;
            if ("SETTLED".equals(t.to())) {
                Audit.change(t.event(), sheet, by, "person=" + stored.person(), "amount=" + claim.amount(),
                        "date=" + claim.date(), "number=" + auditNumber,
                        "due=" + (settledDue == null ? "n/a" : claim.settledDue()));
            } else {
                audit(t.event(), sheet, by, stored.person(), claim, auditNumber);
            }
            before.audit(c, by);
            return claim;
        });
        ctx.json(saved);
    }

    private record Stored(Claim claim, String person) {
    }

    /** The claim {@code claimId} on the sheet with its person's name; 404 when there is none. */
    private static Stored stored(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.claim_number,"
                        + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due"
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                        + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                Claim claim = new Claim(claimId, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                        rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                        rs.getObject(7, Integer.class), money(rs.getBigDecimal(8)), rs.getString(9),
                        rs.getBoolean(10), money(rs.getBigDecimal(11)));
                return new Stored(claim, rs.getString(6));
            }
        }
    }

    /** Amounts as the screen shows them (two decimals), dates as yyyy-mm-dd. */
    private static void audit(String event, String sheet, String by, String person, Claim claim) {
        audit(event, sheet, by, person, claim, claim.number());
    }

    /** A claim with a number carries {@code number=} at the end of its audit line. */
    private static void audit(String event, String sheet, String by, String person, Claim claim, Integer number) {
        if (number == null) {
            Audit.change(event, sheet, by, "person=" + person, "amount=" + claim.amount(), "date=" + claim.date());
        } else {
            Audit.change(event, sheet, by, "person=" + person, "amount=" + claim.amount(), "date=" + claim.date(),
                    "number=" + number);
        }
    }

    /**
     * Takes the sheet's next claim number. The increment locks the sheet's row until the transaction
     * ends, so two claims opened at once get different numbers, with no gaps.
     */
    private static int nextNumber(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE sheet SET last_claim_number = last_claim_number + 1 WHERE id = ?")) {
            ps.setString(1, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such sheet");
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT last_claim_number FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static Claim claim(long id, long personId, Valid in, String status, Integer number,
            String settledDue, String openedBy, boolean stated, String statedDue) {
        return new Claim(id, personId, in.amount().toPlainString(), in.date().toString(), in.note(), status, number,
                settledDue, openedBy, stated, statedDue);
    }

    /** Two decimals, or null. */
    static String money(BigDecimal v) {
        return v == null ? null : v.setScale(2).toPlainString();
    }

    /** amount × pct / 100, rounded half to even to the cent (as the screen works it); null without a rate. */
    static BigDecimal due(BigDecimal amount, BigDecimal pct) {
        return pct == null ? null : amount.multiply(pct).movePointLeft(2).setScale(2, RoundingMode.HALF_EVEN);
    }

    /**
     * What a sheet's late charge works from: its today, its terms and its late percent. A claim is
     * overdue when it is OPEN and its due-by (its date plus the terms) is before today.
     */
    record Late(LocalDate today, int terms, BigDecimal pct) {

        static Late of(Connection c, String sheet) throws SQLException {
            return new Late(SheetController.today(c, sheet), SettingController.terms(c, sheet),
                    SettingController.latePct(c, sheet));
        }

        /** The full 30 days an OPEN claim dated {@code date} is overdue on today; 0 when it is not. */
        int periods(String status, LocalDate date) {
            if (!"OPEN".equals(status)) {
                return 0;
            }
            long days = java.time.temporal.ChronoUnit.DAYS.between(date.plusDays(terms), today);
            return days <= 0 ? 0 : (int) (days / 30);
        }

        /**
         * The figure with its late charge on top: the late percent of the figure for every full 30
         * days the claim is overdue, rounded like a due. A null figure stays null.
         */
        BigDecimal withCharge(BigDecimal figure, String status, LocalDate date) {
            int n = periods(status, date);
            if (figure == null || n == 0 || pct.signum() == 0) {
                return figure;
            }
            return figure.add(due(figure, pct.multiply(BigDecimal.valueOf(n))));
        }
    }

    /** A live due raised to the sheet's floor; null (no rate) stays null. */
    static BigDecimal floored(BigDecimal due, BigDecimal floor) {
        return due == null || floor == null || due.compareTo(floor) >= 0 ? due : floor.setScale(2);
    }

    /**
     * The sheet's rate in force on {@code date} for the grade the person has on that date: the one
     * whose from-date is the latest on or before it (no from-date: from the beginning of time); null
     * when there is none.
     */
    private static BigDecimal rateOn(Connection c, String sheet, long personId, LocalDate date)
            throws SQLException {
        String grade = PersonController.gradeOn(
                PersonController.grades(c, sheet).getOrDefault(personId, List.of()), date);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.pct FROM rate r WHERE r.sheet_id = ? AND r.grade = ?"
                        + " AND (r.from_date IS NULL OR r.from_date <= ?)"
                        + " ORDER BY r.from_date DESC NULLS LAST FETCH FIRST 1 ROW ONLY")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private static Valid valid(ClaimInput in, LocalDate today) {
        String amount = in == null || in.amount() == null ? "" : in.amount().trim();
        String date = in == null || in.date() == null ? "" : in.date().trim();
        String note = in == null || in.note() == null ? "" : in.note().trim();
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("The amount must be 0.00 or more, with up to two decimals");
        }
        LocalDate d;
        try {
            d = date.isEmpty() ? today : LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The date must be yyyy-mm-dd");
        }
        return new Valid(new BigDecimal(amount).setScale(2), d, note);
    }

    /** The name of the person {@code personId} on the sheet; 404 when there is no such person. */
    private static String personName(Connection c, String sheet, long personId) throws SQLException {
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
