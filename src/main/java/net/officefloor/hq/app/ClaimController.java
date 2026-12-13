package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A person's claims: an amount (up to two decimals; a negative one is a correction), a date and a note. */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.99");
    /** A line's quantity as typed: a whole number (at most six digits). */
    private static final Pattern QTY = Pattern.compile("\\d{1,6}");
    /** A line's unit amount as typed: 0 or more, with up to two decimals. */
    private static final Pattern UNIT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private ClaimController() {
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> claims = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT " + COLUMNS + " FROM claim WHERE sheet_id = ? ORDER BY list_seq DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(claim(rs));
                }
            }
            withLogs(c, sheet, claims);
        }
        ctx.json(claims);
    }

    /** The columns {@link #claim(ResultSet)} reads, in its order. */
    static final String COLUMNS =
            "id, person_id, amount, claim_date, note, status, number, due, opened_by, stated, stated_due, corrects, due_by, settle_batch";

    /** A claim read from a row of {@link #COLUMNS}. */
    static Map<String, Object> claim(ResultSet rs) throws SQLException {
        Map<String, Object> m = claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3),
                rs.getDate(4).toLocalDate(), rs.getString(5), rs.getString(6),
                rs.getString(7), rs.getBigDecimal(8), rs.getString(9),
                rs.getString(12), rs.getDate(13).toLocalDate());
        long batch = rs.getLong(14);
        m.put("batch", rs.wasNull() ? null : batch);
        return withStated(m, rs.getBoolean(10), rs.getBigDecimal(11));
    }

    private static Map<String, Object> withStated(Map<String, Object> m, boolean stated, BigDecimal statedDue) {
        m.put("stated", stated);
        m.put("statedDue", statedDue == null ? null : statedDue.setScale(2).toPlainString());
        return m;
    }

    /** POST /api/sheets/{id}/people/{personId}/claims {amount, date, note} — adds a claim. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId = id(ctx.pathParam("personId"), "No such person");
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            ctx.json(add(c, sheet, user, personId, body));
        }
    }

    /**
     * Adds a claim from the claim form's fields ({@code body}) by every rule of the claim form, inside the
     * caller's connection (auto-commit off), and commits it with its CLAIM_ADDED line and the rollup.
     */
    static Map<String, Object> add(Connection c, String sheet, String user, long personId, Map<?, ?> body)
            throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        String personName = personName(c, sheet, personId);
        Fields f = fields(body, c, sheet);
        PeriodController.refuseIfClosed(c, sheet, dueByFor(c, sheet, personId, f.date));
        PersonController.refuseIfRetired(c, sheet, personId, f.date);
        refuseBadCorrection(c, sheet, personId, f);
        String ref = ref(body);
        refuseUsedRef(c, sheet, ref, null);
        String tags = tags(body);
        Map<String, Object> claim = insert(c, sheet, user, personId, personName, f, ref, tags);
        Rollup.audit(c, sheet, user, before);
        c.commit();
        return claim;
    }

    /**
     * Adds a DRAFT claim inside the caller's transaction and writes its CLAIM_ADDED line (the caller
     * follows it with the rollup). The fields must already be checked, the closed periods included.
     */
    static Map<String, Object> insert(Connection c, String sheet, String user, long personId, String personName,
            Fields f) throws SQLException {
        return insert(c, sheet, user, personId, personName, f, null);
    }

    /** As {@link #insert(Connection, String, String, long, String, Fields)}, with the claim's external reference (null: none), already checked. */
    static Map<String, Object> insert(Connection c, String sheet, String user, long personId, String personName,
            Fields f, String ref) throws SQLException {
        return insert(c, sheet, user, personId, personName, f, ref, null);
    }

    /** As {@link #insert(Connection, String, String, long, String, Fields, String)}, with the claim's tags (normalised, see {@link #tags(Map)}; null: none). */
    static Map<String, Object> insert(Connection c, String sheet, String user, long personId, String personName,
            Fields f, String ref, String tags) throws SQLException {
        // The due-by is fixed now: the claim's date plus the person's own terms, else their grade's, else the sheet's, in force on the day it is created (the sheet's today).
        int terms = PersonController.claimTerms(c, sheet, personId);
        LocalDate dueBy = HolidayController.addBusinessDays(c, sheet, f.date, terms);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, ext_ref, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, f.amount);
            ps.setDate(4, Date.valueOf(f.date));
            ps.setString(5, f.note);
            ps.setString(6, f.corrects);
            ps.setDate(7, Date.valueOf(dueBy));
            ps.setString(8, ref);
            ps.setString(9, tags);
            ps.setInt(10, terms);
            ps.executeUpdate();
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            // Written only once the change has been accepted; committed after the record is kept.
            useTags(c, sheet, tags);
            List<String> fields = new ArrayList<>(List.of("person=" + personName,
                    "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date));
            if (ref != null) {
                fields.add("ref=" + ref);
            }
            if (tags != null) {
                fields.add("tags=" + tags);
            }
            Audit.change("CLAIM_ADDED", sheet, user, fields.toArray(new String[0]));
            if (PeriodController.softClosedAt(c, sheet, dueBy)) {
                try (PreparedStatement lp = c.prepareStatement("UPDATE claim SET late_entry = TRUE WHERE id = ?")) {
                    lp.setLong(1, id);
                    lp.executeUpdate();
                }
                audit("LATE_ENTRY", sheet, user, personName, f);
            }
            log(c, sheet, id, "DRAFT", user);
            return withLog(c, sheet, withStated(claim(id, personId, f.amount, f.date, f.note, "DRAFT", null, null, null,
                    f.corrects, dueBy), false, null));
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId} {amount, date, note} — edits a DRAFT claim; any other is refused. */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.before(c, sheet);
            long personId;
            String personName;
            String status;
            String number;
            BigDecimal due;
            String openedBy;
            boolean stated;
            BigDecimal statedDue;
            LocalDate dueBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, p.name, cl.status, cl.number, cl.due, cl.opened_by, cl.stated, cl.stated_due, "
                            + "cl.claim_date, cl.due_by, cl.locked_by "
                            + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                            + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    personId = rs.getLong(1);
                    personName = rs.getString(2);
                    status = rs.getString(3);
                    number = rs.getString(4);
                    due = rs.getBigDecimal(5);
                    openedBy = rs.getString(6);
                    stated = rs.getBoolean(7);
                    statedDue = rs.getBigDecimal(8);
                    dueBy = rs.getDate(10).toLocalDate();
                    // The claim's period is the one its due-by (fixed at creation, kept by an edit) falls in.
                    PeriodController.refuseIfClosed(c, sheet, dueBy);
                    refuseLockedByOther(rs.getString(11), user);
                }
            }
            // Only a DRAFT can be edited: to change an open claim, void it and add a new one.
            if (!"DRAFT".equals(status)) {
                throw new ConflictResponse("A " + status + " claim cannot be edited");
            }
            Fields f = fields(ctx, c, sheet);
            // A claim with lines takes its amount from them: an edit may not type another.
            BigDecimal lined = linesTotalOrNull(c, sheet, claimId);
            if (lined != null && lined.compareTo(f.amount) != 0) {
                throw new ConflictResponse("The claim's amount comes from its lines",
                        Map.of("reason", "CLAIM_HAS_LINES", "amount", lined.toPlainString()));
            }
            PersonController.refuseIfRetired(c, sheet, personId, f.date);
            refuseBadCorrection(c, sheet, personId, f, claimId);
            String ref = ref(ctx.bodyAsClass(Map.class));
            refuseUsedRef(c, sheet, ref, claimId);
            String tags = tags(ctx.bodyAsClass(Map.class));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ext_ref = ?, tags = ?, locked_by = NULL, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, f.amount);
                ps.setDate(2, Date.valueOf(f.date));
                ps.setString(3, f.note);
                ps.setString(4, f.corrects);
                ps.setString(5, ref);
                ps.setString(6, tags);
                ps.setString(7, user);
                ps.setLong(8, claimId);
                ps.setString(9, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            useTags(c, sheet, tags);
            audit("CLAIM_EDITED", sheet, user, personName, f, number);
            Rollup.audit(c, sheet, user, before);
            c.commit();
            ctx.json(withLog(c, sheet, withStated(claim(claimId, personId, f.amount, f.date, f.note, status, number, due,
                    openedBy, f.corrects, dueBy), stated, statedDue)));
        }
    }

    /**
     * Opens one claim inside the caller's transaction exactly as its open button would, writing
     * CLAIM_OPENED and the rollup; refuses (as the button would) when it cannot be opened.
     */
    /** Refuses opening a claim of a person who already has the sheet's maximum of OPEN or PENDING claims. */
    private static void refuseOverMaxOpen(Connection c, String sheet, long personId) throws SQLException {
        Integer max = SettingsController.maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ? "
                + "AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getLong(1) >= max) {
                    throw new ConflictResponse("The person already has " + max + " open claims",
                            Map.of("reason", "MAX_OPEN"));
                }
            }
        }
    }

    static Map<String, Object> open(Connection c, String sheet, String user, long claimId) throws SQLException {
        return changeStatus(c, sheet, user, claimId, "open", TRANSITIONS.get("open"), "");
    }

    /**
     * Sets a DRAFT claim's amount (and, when given, its external reference) inside the caller's
     * transaction by the claim editor's rules, writing CLAIM_EDITED when the amount changes. The
     * caller follows it with the rollup.
     */
    static void editAmount(Connection c, String sheet, String user, long claimId, BigDecimal amount, String ref)
            throws SQLException {
        long personId;
        String personName;
        Fields f;
        String number;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, p.name, cl.status, cl.number, cl.claim_date, cl.note, cl.corrects, cl.due_by, "
                        + "cl.locked_by, cl.amount "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personId = rs.getLong(1);
                personName = rs.getString(2);
                if (!"DRAFT".equals(rs.getString(3))) {
                    throw new ConflictResponse("A " + rs.getString(3) + " claim cannot be edited");
                }
                number = rs.getString(4);
                PeriodController.refuseIfClosed(c, sheet, rs.getDate(8).toLocalDate());
                refuseLockedByOther(rs.getString(9), user);
                f = new Fields(amount, rs.getDate(5).toLocalDate(), rs.getString(6), rs.getString(7));
                if (rs.getBigDecimal(10).compareTo(amount) == 0 && ref == null) {
                    return;
                }
            }
        }
        BigDecimal lined = linesTotalOrNull(c, sheet, claimId);
        if (lined != null && lined.compareTo(amount) != 0) {
            throw new ConflictResponse("The claim's amount comes from its lines",
                    Map.of("reason", "CLAIM_HAS_LINES", "amount", lined.toPlainString()));
        }
        PersonController.refuseIfRetired(c, sheet, personId, f.date);
        refuseBadCorrection(c, sheet, personId, f, claimId);
        refuseUsedRef(c, sheet, ref, claimId);
        BigDecimal was;
        try (PreparedStatement ps = c.prepareStatement("SELECT amount FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                was = rs.getBigDecimal(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, ext_ref = COALESCE(?, ext_ref), locked_by = NULL, edited_by = ? "
                        + "WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, ref);
            ps.setString(3, user);
            ps.setLong(4, claimId);
            ps.setString(5, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        if (was.compareTo(amount) != 0) {
            audit("CLAIM_EDITED", sheet, user, personName, f, number);
        }
    }

    /** Refuses a change to a claim whose editor another user has open. */
    private static void refuseLockedByOther(String lockedBy, String user) {
        if (lockedBy != null && !lockedBy.equals(user)) {
            throw new ConflictResponse("The claim is being edited by " + lockedBy, Map.of("reason", "CLAIM_LOCKED", "by", lockedBy));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lock — opens the claim's editor for the user, locking the
     * claim for everyone else until it is saved or cancelled or the sheet's today changes. A claim
     * that cannot be edited (not a DRAFT, or dated in a closed period) is refused and takes no lock,
     * as is one another user holds. Writes no audit line.
     */
    public static void lock(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT status, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    String status = rs.getString(1);
                    if (!"DRAFT".equals(status)) {
                        throw new ConflictResponse("A " + status + " claim cannot be edited", Map.of("reason", "NOT_EDITABLE"));
                    }
                    PeriodController.refuseIfClosed(c, sheet, rs.getDate(2).toLocalDate());
                    refuseLockedByOther(rs.getString(3), user);
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, user);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            c.commit();
            ctx.json(read(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/review-assign {user} — a steward (by role or delegation)
     * assigns a REVIEW claim to a user. Refused for a blank user, a claim in any other status, and
     * anyone but a steward. Writes REVIEW_ASSIGNED naming the claim and ending with the user.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        String assignee = text(body.get("user"));
        if (assignee.isEmpty() || assignee.length() > 200) {
            throw new BadRequestResponse("A user name is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("Only a steward can assign a review", Map.of("reason", "NOT_STEWARD"));
            }
            String personName;
            BigDecimal amount;
            LocalDate date;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.status, p.name, cl.amount, cl.claim_date FROM claim cl JOIN person p ON p.id = cl.person_id "
                            + "WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    String status = rs.getString(1);
                    if (!"REVIEW".equals(status)) {
                        throw new ConflictResponse("A " + status + " claim cannot be assigned for review",
                                Map.of("reason", "STATUS"));
                    }
                    personName = rs.getString(2);
                    amount = rs.getBigDecimal(3);
                    date = rs.getDate(4).toLocalDate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET review_assignee = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                ps.setString(1, assignee);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            Audit.change("REVIEW_ASSIGNED", sheet, user, "person=" + personName,
                    "amount=" + amount.setScale(2).toPlainString(), "date=" + date, "user=" + assignee);
            c.commit();
            ctx.json(read(c, sheet, claimId));
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId}/unlock — the user cancels the claim's editor, releasing their lock. */
    public static void unlock(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setString(3, user);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                }
            }
            ctx.json(read(c, sheet, claimId));
        }
    }

    /** The status each action moves a claim to, and the statuses it may move from. */
    private record Transition(String to, Set<String> from, String event) {
    }

    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "open", new Transition("OPEN", Set.of("DRAFT"), "CLAIM_OPENED"),
            "settle", new Transition("SETTLED", Set.of("OPEN"), "CLAIM_SETTLED"),
            "void", new Transition("VOID", Set.of("DRAFT", "OPEN", "PENDING", "SETTLED", "REVIEW"), "CLAIM_VOIDED"),
            "review", new Transition("OPEN", Set.of("REVIEW"), "CLAIM_OPENED"),
            "approve", new Transition("SETTLED", Set.of("PENDING"), "CLAIM_APPROVED"),
            "reject", new Transition("OPEN", Set.of("PENDING"), "CLAIM_REJECTED"),
            "delete", new Transition("DELETED", Set.of("DRAFT"), "CLAIM_DELETED"),
            "restore", new Transition("DRAFT", Set.of("DELETED"), "CLAIM_RESTORED"));

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} {reason?} — opens, settles or voids a claim, or
     * approves or rejects (with a reason) a PENDING one; also defers, adds a proof, re-settles and
     * (a steward, {date}) re-dates a claim.
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        if ("defer".equals(ctx.pathParam("action"))) {
            Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
            String untilText = text(body.get("until"));
            LocalDate until;
            try {
                until = LocalDate.parse(untilText, ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The date to defer to must be yyyy-mm-dd");
            }
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<String, Object> claim = defer(c, sheet, text(ctx.header("X-User")), claimId, until);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        if ("comment".equals(ctx.pathParam("action"))) {
            Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
            String commentText = text(body.get("text"));
            if (commentText.isEmpty()) {
                throw new BadRequestResponse("A comment needs some text");
            }
            if (commentText.length() > 2000) {
                throw new BadRequestResponse("The comment is too long");
            }
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<String, Object> claim = comment(c, sheet, text(ctx.header("X-User")), claimId, commentText);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        if ("line".equals(ctx.pathParam("action"))) {
            Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
            String label = text(body.get("label"));
            if (label.isEmpty()) {
                throw new BadRequestResponse("A line needs a label");
            }
            if (label.length() > 200) {
                throw new BadRequestResponse("The label is too long");
            }
            String qtyText = text(body.get("qty"));
            if (!QTY.matcher(qtyText).matches()) {
                throw new BadRequestResponse("The quantity must be a whole number, at least 1");
            }
            int qty = Integer.parseInt(qtyText);
            if (qty < 1) {
                throw new BadRequestResponse("The quantity must be a whole number, at least 1");
            }
            String unitText = text(body.get("unit"));
            if (!UNIT.matcher(unitText).matches()) {
                throw new BadRequestResponse("The unit amount must have up to two decimals");
            }
            BigDecimal unit = new BigDecimal(unitText).setScale(2);
            if (unit.compareTo(MAX_AMOUNT) > 0) {
                throw new BadRequestResponse("The unit amount is too large");
            }
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<String, Object> claim = addLine(c, sheet, text(ctx.header("X-User")), claimId, label, qty, unit);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        if ("proof".equals(ctx.pathParam("action"))) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
                String kind = text(body.get("kind"));
                Map<String, Object> claim = addProof(c, sheet, text(ctx.header("X-User")), claimId, kind);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        if ("redate".equals(ctx.pathParam("action"))) {
            Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
            LocalDate newDate;
            try {
                newDate = LocalDate.parse(text(body.get("date")), ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The new date must be yyyy-mm-dd");
            }
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<String, Object> claim = redate(c, sheet, text(ctx.header("X-User")), claimId, newDate);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        if ("due-by".equals(ctx.pathParam("action"))) {
            Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
            LocalDate newDueBy;
            try {
                newDueBy = LocalDate.parse(text(body.get("date")), ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The new due-by must be yyyy-mm-dd");
            }
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    Map<String, Object> claim = setDueBy(c, sheet, text(ctx.header("X-User")), claimId, newDueBy);
                    c.commit();
                    ctx.json(claim);
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                }
            }
            return;
        }
        if ("waive".equals(ctx.pathParam("action"))) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<String, Object> claim = waive(c, sheet, text(ctx.header("X-User")), claimId);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        if ("hold".equals(ctx.pathParam("action"))) {
            String user = text(ctx.header("X-User"));
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    Rollup.Snapshot before = Rollup.before(c, sheet);
                    toggleHold(c, sheet, user, claimId);
                    Rollup.audit(c, sheet, user, before);
                    Map<String, Object> claim = read(c, sheet, claimId);
                    c.commit();
                    ctx.json(claim);
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                }
            }
            return;
        }
        if ("share".equals(ctx.pathParam("action"))) {
            Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
            long withId = id(text(body.get("personId")), "No such person");
            String shareText = text(body.get("share"));
            if (!SHARE.matcher(shareText).matches()) {
                throw new BadRequestResponse("The share must be a percent with up to two decimals");
            }
            BigDecimal share = new BigDecimal(shareText).setScale(2);
            if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
                throw new BadRequestResponse("The share must be more than 0.00 and at most 100.00");
            }
            String user = text(ctx.header("X-User"));
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    Rollup.Snapshot before = Rollup.before(c, sheet);
                    share(c, sheet, user, claimId, withId, share);
                    Rollup.audit(c, sheet, user, before);
                    Map<String, Object> claim = read(c, sheet, claimId);
                    c.commit();
                    ctx.json(claim);
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                }
            }
            return;
        }
        if ("remind".equals(ctx.pathParam("action"))) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<String, Object> claim = remind(c, sheet, text(ctx.header("X-User")), claimId);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        if ("resettle".equals(ctx.pathParam("action"))) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Map<String, Object> claim = resettle(c, sheet, text(ctx.header("X-User")), claimId);
                c.commit();
                ctx.json(claim);
            }
            return;
        }
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("No such action");
        }
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String reason = "";
            if ("reject".equals(ctx.pathParam("action"))) {
                Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
                reason = text(body.get("reason"));
                if (reason.isEmpty()) {
                    throw new BadRequestResponse("A reason is required to reject a claim");
                }
                if (reason.length() > 2000) {
                    throw new BadRequestResponse("The reason is too long");
                }
            }
            if ("void".equals(ctx.pathParam("action"))) {
                Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
                reason = text(body.get("reason"));
            }
            // A settle may be made as of a date: {on}, yyyy-mm-dd (blank for the sheet's today).
            LocalDate on = null;
            if ("settle".equals(ctx.pathParam("action"))) {
                Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
                String onText = text(body.get("on"));
                if (!onText.isEmpty()) {
                    try {
                        on = LocalDate.parse(onText, ISO_DATE);
                    } catch (DateTimeParseException e) {
                        throw new BadRequestResponse("The date to settle as of must be yyyy-mm-dd");
                    }
                }
            }
            Map<String, Object> claim = changeStatus(c, sheet, user, claimId, ctx.pathParam("action"), t, reason,
                    false, on);
            c.commit();
            ctx.json(claim);
        }
    }

    /**
     * POST /api/sheets/{id}/claims/open {ids} — opens the given claims together. Each is opened in
     * list order (people in list order, newest claim first within a person), as if opened alone, so
     * each takes the next number; one that cannot be opened is left as it is. Answers how many were
     * opened and how many were refused.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        int[] counts = bulk(ctx, "open");
        ctx.json(Map.of("opened", counts[0], "refused", counts[1]));
    }

    /**
     * POST /api/sheets/{id}/claims/settle {ids} — settles the given claims together, all or nothing.
     * If any of them cannot be settled by the signed-in user (any refusal settling it alone would give;
     * going to PENDING is not one), none is settled, every one counts as refused and nothing is
     * written. Otherwise each is settled in list order (people in list order, newest claim first
     * within a person) by the rules of settling it alone, in one transaction, and after the claims'
     * own lines a BATCH_SETTLED line gives the batch number, the claims in it and the frozen figures
     * of those SETTLED added up. Answers how many were settled and how many were refused.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Set<Long> wanted = wantedIds(ctx);
        List<Long> ordered = listOrder(sheet, wanted);
        if (ordered.size() < wanted.size()) {
            ctx.json(Map.of("settled", 0, "refused", wanted.size()));
            return;
        }
        Transition t = TRANSITIONS.get("settle");
        long batch = 0;
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Audit.hold();
            try {
                for (long claimId : ordered) {
                    Map<String, Object> claim = changeStatus(c, sheet, user, claimId, "settle", t, "");
                    batch = joinSettleBatch(c, sheet, claimId, batch);
                    if ("SETTLED".equals(claim.get("status")) && claim.get("due") != null) {
                        total = total.add(new BigDecimal((String) claim.get("due")));
                    }
                }
                if (batch != 0) {
                    Audit.change("BATCH_SETTLED", sheet, user, "batch=" + batch, "count=" + ordered.size(),
                            "total=" + total.setScale(2).toPlainString());
                }
                c.commit();
                Audit.release();
            } catch (io.javalin.http.HttpResponseException e) {
                c.rollback();
                Audit.discard();
                ctx.json(Map.of("settled", 0, "refused", wanted.size()));
                return;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                Audit.discard();
                throw e;
            }
        }
        ctx.json(Map.of("settled", ordered.size(), "refused", 0));
    }

    /** GET /api/sheets/{id}/claims/settle-batch — the number of the sheet's last settle batch (0 for none). */
    public static void lastSettleBatch(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long last = 0;
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT last_settle_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    last = rs.getLong(1);
                }
            }
        }
        ctx.json(Map.of("lastBatch", last));
    }

    /**
     * Puts a claim just settled by a bulk settle into the batch: the first claim it settles takes the
     * sheet's next batch number, inside the bulk settle's transaction; answers the batch number.
     */
    private static long joinSettleBatch(Connection c, String sheet, long claimId, long batch) throws SQLException {
        if (batch == 0) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET last_settle_batch = last_settle_batch + 1 WHERE id = ?")) {
                ps.setString(1, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT last_settle_batch FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    batch = rs.getLong(1);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET settle_batch = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, batch);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        return batch;
    }

    /**
     * Applies {@code action} to each claim of the body's {@code ids} in list order, each in its own
     * transaction as if taken alone; answers how many went through and how many were refused.
     */
    private static int[] bulk(Context ctx, String action) throws SQLException {
        return bulk(ctx, action, "");
    }

    /**
     * POST /api/sheets/{id}/claims/void {ids, reason?} — voids the given claims together. Each is voided
     * in list order (people in list order, newest claim first within a person) exactly as voiding it
     * alone, with the given reason, each in its own transaction with its own CLAIM_VOIDED and rollup
     * lines; one that cannot be voided is left as it is. Answers how many were voided and how many
     * were refused.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        String reason = text(ctx.bodyAsClass(Map.class).get("reason"));
        int[] counts = bulk(ctx, "void", reason);
        ctx.json(Map.of("voided", counts[0], "refused", counts[1]));
    }

    /** As {@link #bulk(Context, String)}, giving each claim's move {@code reason}. */
    private static int[] bulk(Context ctx, String action, String reason) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Set<Long> wanted = wantedIds(ctx);
        // The selected claims of the sheet in list order; any id not on the sheet is refused.
        List<Long> ordered = listOrder(sheet, wanted);
        int done = 0;
        int refused = wanted.size() - ordered.size();
        Transition t = TRANSITIONS.get(action);
        for (long claimId : ordered) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    changeStatus(c, sheet, user, claimId, action, t, reason);
                    c.commit();
                    done++;
                } catch (io.javalin.http.HttpResponseException e) {
                    c.rollback();
                    refused++;
                }
            }
        }
        return new int[] {done, refused};
    }

    /** The distinct claim ids of the body's {@code ids}. */
    private static Set<Long> wantedIds(Context ctx) {
        Object raw = ctx.bodyAsClass(Map.class).get("ids");
        if (!(raw instanceof List<?> given)) {
            throw new BadRequestResponse("The claims are required");
        }
        Set<Long> wanted = new java.util.HashSet<>();
        for (Object o : given) {
            wanted.add(id(text(o), "No such claim"));
        }
        return wanted;
    }

    /** The {@code wanted} claims of the sheet in list order (people in list order, newest claim first). */
    private static List<Long> listOrder(String sheet, Set<Long> wanted) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.id FROM claim cl JOIN person p ON p.id = cl.person_id WHERE cl.sheet_id = ? "
                                + "ORDER BY p.list_pos, p.id, cl.list_seq DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (wanted.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        return ordered;
    }

    /**
     * Moves one claim by {@code t} inside the caller's transaction, writing its audit lines and the
     * rollup; refuses (writing nothing) a move its status, period or user does not allow.
     */
    private static Map<String, Object> changeStatus(Connection c, String sheet, String user, long claimId,
            String action, Transition t, String reason) throws SQLException {
        return changeStatus(c, sheet, user, claimId, action, t, reason, false);
    }

    /**
     * As {@link #changeStatus(Connection, String, String, long, String, Transition, String)}; with
     * {@code judgedElsewhere} the four-eyes rules and the proof rule are left out (a part-settle judges
     * them on the original claim).
     */
    private static Map<String, Object> changeStatus(Connection c, String sheet, String user, long claimId,
            String action, Transition t, String reason, boolean judgedElsewhere) throws SQLException {
        return changeStatus(c, sheet, user, claimId, action, t, reason, judgedElsewhere, null);
    }

    /**
     * As {@link #changeStatus(Connection, String, String, long, String, Transition, String, boolean)};
     * a settle with {@code on} (a date on or before the sheet's today) freezes the claim's due as it
     * stood at the end of that date, as the as-of view works it out, and its CLAIM_SETTLED line ends
     * with {@code on=<date>}. A date after today, or a claim that did not exist then, is refused.
     */
    private static Map<String, Object> changeStatus(Connection c, String sheet, String user, long claimId,
            String action, Transition t, String reason, boolean judgedElsewhere, LocalDate on) throws SQLException {
        SheetController.refuseArchived(c, sheet);
        if (on != null && on.isAfter(SheetController.today(c, sheet))) {
            throw new ConflictResponse("A claim cannot be settled as of a date after today",
                    Map.of("reason", "SETTLE_AFTER_TODAY"));
        }
        Rollup.Snapshot before = Rollup.before(c, sheet);
        long personId;
        String personName;
        Fields f;
        String status;
        String number;
        BigDecimal due;
        String grade;
        String openedBy;
        boolean stated;
        BigDecimal statedDue;
        LocalDate dueBy;
        boolean deferred;
        String editedBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.due, cl.person_id, cl.opened_by, "
                        + "cl.stated, cl.stated_due, cl.corrects, cl.due_by, " + Rollup.DEFERRED_SQL + ", cl.edited_by "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                deferred = rs.getBoolean(15);
                personId = rs.getLong(1);
                personName = rs.getString(2);
                f = new Fields(rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getString(13));
                status = rs.getString(6);
                number = rs.getString(7);
                due = rs.getBigDecimal(8);
                grade = PersonController.gradeOn(c, rs.getLong(9), f.date);
                openedBy = rs.getString(10);
                stated = rs.getBoolean(11);
                statedDue = rs.getBigDecimal(12);
                dueBy = rs.getDate(14).toLocalDate();
                editedBy = rs.getString(16);
            }
        }
        // A viewer changes nothing (each claim of a bulk action by a viewer is refused).
        SettingsController.refuseViewer(c, sheet, user);
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        // The permission matrix decides which roles may open, settle or void.
        if (SettingsController.ACTIONS.contains(action) && !SettingsController.allowed(c, sheet, user, action)) {
            throw new ForbiddenResponse("Your role may not " + action + " a claim", Map.of("reason", "NOT_ALLOWED"));
        }
        if (!t.from().contains(status)) {
            throw new ConflictResponse("A " + status + " claim cannot be moved to " + t.to());
        }
        // While the person's flag is in force, only a steward opens their claims.
        if ("open".equals(action)) {
            PersonController.refuseIfFlagged(c, sheet, user, personId);
        }
        // A DELETED claim is restored only on the sheet's today it was deleted (its last DELETED log line).
        if ("restore".equals(action)) {
            LocalDate deletedOn = loggedOn(c, sheet, claimId, "DELETED");
            if (deletedOn == null || !deletedOn.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("A deleted claim can only be restored on the day it was deleted",
                        Map.of("reason", "RESTORE_WINDOW"));
            }
        }
        // Only a steward voids a SETTLED claim, and only within VOID_SETTLED_DAYS of its settlement
        // (the status log's last SETTLED date) by the sheet's today.
        boolean reversing = "void".equals(action) && "SETTLED".equals(status);
        if (reversing) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("Only a steward can void a settled claim",
                        Map.of("reason", "NOT_STEWARD"));
            }
            LocalDate settledOn = settledOn(c, sheet, claimId);
            if (settledOn == null
                    || SheetController.today(c, sheet).isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
                throw new ConflictResponse("A settled claim can only be voided within " + VOID_SETTLED_DAYS
                        + " days of its settlement", Map.of("reason", "VOID_WINDOW"));
            }
        }
        // While the sheet has void reasons, a void needs one from the list; the claim keeps it.
        String voidReason = "void".equals(action) ? VoidReasonController.refuseBadReason(c, sheet, reason) : null;
        // A deferred claim cannot be settled until the sheet's today reaches its deferred-until date.
        if ("settle".equals(action) && deferred) {
            throw new ConflictResponse("A deferred claim cannot be settled", Map.of("reason", "DEFERRED"));
        }
        // Four eyes: the user who opened a claim cannot settle or approve it.
        if (!judgedElsewhere && "SETTLED".equals(t.to()) && user.equals(openedBy)) {
            throw new ForbiddenResponse("The user who opened a claim cannot settle it");
        }
        // ... and neither can the user who last edited it.
        if (!judgedElsewhere && "SETTLED".equals(t.to()) && user.equals(editedBy)) {
            throw new ForbiddenResponse("The user who last edited a claim cannot settle it");
        }
        // Only a steward, or the person's approver, approves or rejects a PENDING claim.
        boolean deciding = "approve".equals(action) || "reject".equals(action);
        if (deciding && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))
                && !PersonController.isApprover(c, sheet, user, personId)) {
            throw new ForbiddenResponse("Only a steward can approve or reject a claim",
                    Map.of("reason", "NOT_STEWARD"));
        }
        // Only a steward reviews a REVIEW claim (making it OPEN).
        if ("review".equals(action) && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("Only a steward can review a claim", Map.of("reason", "NOT_STEWARD"));
        }
        // A claim due above the note threshold in force on its date cannot be opened with an empty note.
        if ("open".equals(action) && (f.note == null || f.note.isBlank())) {
            BigDecimal threshold = SettingsController.history(c, sheet).noteThreshold(f.date);
            BigDecimal shown = threshold == null ? null : shownDue(c, sheet, claimId);
            if (shown != null && shown.compareTo(threshold) > 0) {
                throw new ConflictResponse("The claim needs a note before it can be opened",
                        Map.of("reason", "NEEDS_NOTE"));
            }
        }
        // A period with a cap takes no more of a person's OPEN or PENDING claims than it allows.
        if ("open".equals(action) || "review".equals(action)) {
            PeriodController.refuseOverCap(c, sheet, personId, dueBy);
        }
        // The sheet's maximum of open claims: a person with that many OPEN or PENDING claims opens no more.
        if ("open".equals(action)) {
            refuseOverMaxOpen(c, sheet, personId);
        }
        String to = t.to();
        String event = t.event();
        // A claim due above the review threshold in force on its date goes to REVIEW when opened, with
        // no number yet, for a steward to review (making it OPEN).
        boolean toReview = false;
        if ("open".equals(action)) {
            BigDecimal threshold = SettingsController.history(c, sheet).reviewThreshold(f.date);
            BigDecimal shown = threshold == null ? null : shownDue(c, sheet, claimId);
            if (shown != null && shown.compareTo(threshold) > 0) {
                toReview = true;
                to = "REVIEW";
                event = "CLAIM_REVIEW";
            }
        }
        // Opening records who opened it (also one going to REVIEW); it is kept from then on, also when
        // the claim is voided or reviewed.
        String newOpenedBy = "OPEN".equals(t.to()) && !"review".equals(action) ? user : openedBy;
        // The number the audit line carries: the one the claim had (a claim already numbered keeps it);
        // an unnumbered claim is given the next number of its sequence when it is settled or approved.
        String auditNumber = number;
        // Settling fixes the due at the figure it has now (the one a statement bound it to, if any,
        // a PENDING claim's included); none when that figure is n/a.
        boolean settling = "SETTLED".equals(to);
        if (settling) {
            // The late charge is frozen in with it.
            LocalDate roundDate = roundDate(c, sheet, personId, f.date, f.corrects);
            boolean bound = stated;
            Late late = Late.of(c, sheet);
            // A statement binds the due as shown, late charge included: it is frozen as it is.
            due = on != null ? dueAsOf(sheet, claimId, on) : bound ? statedDue : dueOf(liveDue(c, sheet, grade, f.amount, f.date, roundDate, claimId), f.amount,
                    lateStatus(status, waived(c, sheet, claimId)), f.date, late.lateFrom(grade, f.date, dueBy), roundDate, late);
            // A claim due above the proof threshold in force on its date needs a proof to be settled
            // or approved; this is decided before the clerk limit, so such a claim never goes to PENDING.
            if (!judgedElsewhere) {
                refuseWithoutProof(c, sheet, claimId, grade, f.date, due);
            }
            // A clerk settles only a claim whose due is at or below the clerk limit in force for its
            // person's grade (n/a is within any); one above it goes to PENDING for a steward to approve.
            if ("settle".equals(action) && due != null
                    && SettingsController.CLERK.equals(SettingsController.roleOf(c, sheet, user))) {
                BigDecimal limit = SettingsController.clerkLimitOf(c, sheet, personId);
                if (limit != null && due.compareTo(limit) > 0) {
                    to = "PENDING";
                    event = "CLAIM_PENDING";
                    settling = false;
                    due = null;
                }
            }
        }
        // A claim receives its number when it is settled or approved (not when it goes to PENDING);
        // a voided claim keeps its number (it is never reused).
        if (settling && auditNumber == null) {
            auditNumber = nextNumber(c, sheet, dueBy);
        }
        String newNumber = auditNumber;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET status = ?, number = ?, due = ?, opened_by = ?, "
                        + "void_reason = CASE WHEN ? THEN ? ELSE void_reason END "
                        + "WHERE id = ? AND sheet_id = ? AND status = ?")) {
            ps.setString(1, to);
            ps.setString(2, newNumber);
            ps.setBigDecimal(3, due);
            ps.setString(4, newOpenedBy);
            ps.setBoolean(5, "VOID".equals(to));
            ps.setString(6, voidReason);
            ps.setLong(7, claimId);
            ps.setString(8, sheet);
            ps.setString(9, status);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        if (settling) {
            List<String> fields = new ArrayList<>(List.of("person=" + personName,
                    "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date, "number=" + auditNumber,
                    "due=" + (due == null ? "n/a" : due.toPlainString())));
            // A settle made as of a date ends with that date.
            if (on != null) {
                fields.add("on=" + on);
            }
            Audit.change(event, sheet, user, fields.toArray(new String[0]));
            PersonController.notifyWatchers(c, sheet, user, personId, personName, auditNumber);
        } else if (reversing || ("void".equals(action) && voidReason != null)) {
            // A void's line ends with the reason it was given, when one was.
            List<String> fields = new ArrayList<>(List.of("person=" + personName,
                    "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date));
            if (auditNumber != null || reversing) {
                fields.add("number=" + auditNumber);
            }
            if (reversing) {
                fields.add("reversed=" + (due == null ? "n/a" : due.setScale(2).toPlainString()));
            }
            if (voidReason != null) {
                fields.add("reason=" + voidReason);
            }
            Audit.change(event, sheet, user, fields.toArray(new String[0]));
        } else if ("reject".equals(action)) {
            List<String> fields = new ArrayList<>(List.of("person=" + personName,
                    "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date));
            if (auditNumber != null) {
                fields.add("number=" + auditNumber);
            }
            fields.add("reason=" + reason);
            Audit.change(event, sheet, user, fields.toArray(new String[0]));
        } else if ("review".equals(action)) {
            audit("CLAIM_REVIEWED", sheet, user, personName, f);
            audit(event, sheet, user, personName, f, auditNumber);
        } else {
            audit(event, sheet, user, personName, f, auditNumber);
        }
        log(c, sheet, claimId, to, user);
        Rollup.audit(c, sheet, user, before);
        return withLog(c, sheet, withStated(claim(claimId, personId, f.amount, f.date, f.note, to, newNumber, due,
                newOpenedBy, f.corrects, dueBy), stated, statedDue));
    }

    /**
     * A claim's due as the screen showed it at the end of {@code on}, worked out from the sheet as it
     * stood then (the as-of view); refuses a claim that did not exist then. Null when it is n/a.
     */
    private static BigDecimal dueAsOf(String sheet, long claimId, LocalDate on) throws SQLException {
        Object[] found = AsOf.read(sheet, on, ac -> {
            Database.readAsOf(true);
            try {
                try (PreparedStatement ps = ac.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                    }
                }
                return new Object[] {shownDue(ac, sheet, claimId)};
            } finally {
                Database.readAsOf(false);
            }
        });
        if (found == null) {
            throw new ConflictResponse("The claim did not exist on " + on, Map.of("reason", "SETTLE_BEFORE_CLAIM"));
        }
        return (BigDecimal) found[0];
    }

    /** How many days after its settlement a steward may still void a SETTLED claim. */
    private static final int VOID_SETTLED_DAYS = 7;

    /** The date of a claim's last status log line with the given status (null when it has none). */
    private static LocalDate loggedOn(Connection c, String sheet, long claimId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT on_date FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The date of a claim's last SETTLED status log line (null when it has none). */
    private static LocalDate settledOn(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT MAX(on_date) FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /**
     * Defers an OPEN claim (not in a closed period) to {@code until}, a date after the sheet's today,
     * inside the caller's transaction: until the sheet's today reaches that date it counts in no
     * total, is not overdue, cannot be settled and is left unbound by a statement. A claim a statement
     * binds stays in the totals and can be settled while bound: its deferral takes effect only once the
     * binding ends (the statement is cancelled, or the next one leaves it unbound). Writes
     * CLAIM_DEFERRED and the rollup.
     */
    private static Map<String, Object> defer(Connection c, String sheet, String user, long claimId, LocalDate until)
            throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        String personName;
        Fields f;
        String status;
        String number;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.corrects "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(7));
                status = rs.getString(5);
                number = rs.getString(6);
            }
        }
        PeriodController.refuseIfClosed(c, sheet, storedDueBy(c, sheet, claimId));
        if (!"OPEN".equals(status)) {
            throw new ConflictResponse("A " + status + " claim cannot be deferred");
        }
        if (!until.isAfter(SheetController.today(c, sheet))) {
            throw new BadRequestResponse("A claim can only be deferred to a date after today");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
            ps.setDate(1, Date.valueOf(until));
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Audit.change("CLAIM_DEFERRED", sheet, user, withNumber(number, List.of("person=" + personName,
                "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date), "until=" + until));
        Rollup.audit(c, sheet, user, before);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return withLog(c, sheet, claim(rs));
            }
        }
    }

    /** The statuses a claim may be re-dated from. */
    private static final Set<String> REDATABLE = Set.of("OPEN", "PENDING");

    /**
     * A steward re-dates an OPEN or PENDING claim inside the caller's transaction. Refuses a claim in a
     * closed period, a new date inside one or after its person's retirement, and anyone but a steward.
     * The due-by and any figure a statement bound stay as they were; the claim's period follows the new
     * date. An OPEN or PENDING claim has no number yet: it takes one, by the date that places it then,
     * when it is settled or approved. Writes CLAIM_REDATED and the rollup.
     */
    private static Map<String, Object> redate(Connection c, String sheet, String user, long claimId, LocalDate newDate)
            throws SQLException {
        SheetController.refuseArchived(c, sheet);
        SettingsController.refuseViewer(c, sheet, user);
        Rollup.Snapshot before = Rollup.before(c, sheet);
        long personId;
        String personName;
        Fields f;
        String status;
        String number;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.corrects "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personId = rs.getLong(1);
                personName = rs.getString(2);
                f = new Fields(rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5), rs.getString(8));
                status = rs.getString(6);
                number = rs.getString(7);
            }
        }
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("Only a steward can re-date a claim", Map.of("reason", "NOT_STEWARD"));
        }
        if (!REDATABLE.contains(status)) {
            throw new ConflictResponse("A " + status + " claim cannot be re-dated", Map.of("reason", "STATUS"));
        }
        // The claim's period follows its due-by, which a re-date leaves as it is: so does its number.
        PeriodController.refuseIfClosed(c, sheet, storedDueBy(c, sheet, claimId));
        PersonController.refuseIfRetired(c, sheet, personId, newDate);
        LocalDate oldDate = f.date;
        String newNumber = number;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET claim_date = ?, number = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
            ps.setDate(1, Date.valueOf(newDate));
            ps.setString(2, newNumber);
            ps.setLong(3, claimId);
            ps.setString(4, sheet);
            ps.setString(5, status);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Audit.change("CLAIM_REDATED", sheet, user, withNumber(newNumber, List.of("person=" + personName,
                "amount=" + f.amount.setScale(2).toPlainString(), "date=" + newDate), "old=" + oldDate, "new=" + newDate));
        Rollup.audit(c, sheet, user, before);
        return read(c, sheet, claimId);
    }

    /** The statuses a claim's due-by may be set from. */
    private static final Set<String> DUE_BY_SETTABLE = Set.of("DRAFT", "OPEN", "PENDING");

    /**
     * A steward sets a DRAFT, OPEN or PENDING claim's due-by directly, inside the caller's transaction.
     * Refuses anyone but a steward, any other status, and a claim whose period (by its due-by now or the
     * new one) is closed. The due-by stays as set: a holiday added later does not move it. Overdue, the
     * late charge, grace and the claim's period follow it. Writes CLAIM_DUE_BY_SET and the rollup.
     */
    private static Map<String, Object> setDueBy(Connection c, String sheet, String user, long claimId, LocalDate newDueBy)
            throws SQLException {
        SheetController.refuseArchived(c, sheet);
        SettingsController.refuseViewer(c, sheet, user);
        Rollup.Snapshot before = Rollup.before(c, sheet);
        String personName;
        BigDecimal amount;
        LocalDate date;
        String status;
        String number;
        LocalDate oldDueBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.status, cl.number, cl.due_by "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                amount = rs.getBigDecimal(2);
                date = rs.getDate(3).toLocalDate();
                status = rs.getString(4);
                number = rs.getString(5);
                oldDueBy = rs.getDate(6).toLocalDate();
            }
        }
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("Only a steward can set a claim's due-by", Map.of("reason", "NOT_STEWARD"));
        }
        if (!DUE_BY_SETTABLE.contains(status)) {
            throw new ConflictResponse("A " + status + " claim's due-by cannot be set", Map.of("reason", "STATUS"));
        }
        // The claim leaves the period its due-by is in now and joins the one the new due-by falls in.
        PeriodController.refuseIfClosed(c, sheet, oldDueBy);
        PeriodController.refuseIfClosed(c, sheet, newDueBy);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ? AND status = ?")) {
            ps.setDate(1, Date.valueOf(newDueBy));
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setString(4, status);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Audit.change("CLAIM_DUE_BY_SET", sheet, user, withNumber(number, List.of("person=" + personName,
                "amount=" + amount.setScale(2).toPlainString(), "date=" + date), "old=" + oldDueBy, "new=" + newDueBy));
        Rollup.audit(c, sheet, user, before);
        return read(c, sheet, claimId);
    }

    /** A claim's stored due-by. */
    private static LocalDate storedDueBy(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT due_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /**
     * The due-by a claim of the person dated {@code date} is fixed with when it is created: 
     * the terms-th business day after it, the terms being the person's own, else their grade's, else
     * the sheet's, in force on the day it is created (the sheet's today). Business days skip every Saturday, Sunday and holiday of
     * the sheet (as the holidays stand now). The claim belongs to the period this falls in.
     */
    static LocalDate dueByFor(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return HolidayController.addBusinessDays(c, sheet, date, PersonController.claimTerms(c, sheet, personId));
    }

    /**
     * A steward re-settles a SETTLED claim (not in a closed period), inside the caller's transaction:
     * its due is frozen again at the figure it would have today as an OPEN claim bound by no
     * statement (today's rates, grades, floor and late charge). Writes a SETTLED log line,
     * CLAIM_RESETTLED with the old and new figures, and the rollup.
     */
    private static Map<String, Object> resettle(Connection c, String sheet, String user, long claimId)
            throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        long personId;
        String personName;
        Fields f;
        String status;
        String number;
        BigDecimal oldDue;
        String openedBy;
        boolean stated;
        BigDecimal statedDue;
        LocalDate dueBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.due, "
                        + "cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personId = rs.getLong(1);
                personName = rs.getString(2);
                f = new Fields(rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getString(12));
                status = rs.getString(6);
                number = rs.getString(7);
                oldDue = rs.getBigDecimal(8);
                openedBy = rs.getString(9);
                stated = rs.getBoolean(10);
                statedDue = rs.getBigDecimal(11);
                dueBy = rs.getDate(13).toLocalDate();
            }
        }
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("Only a steward can re-settle a claim", Map.of("reason", "NOT_STEWARD"));
        }
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        if (!"SETTLED".equals(status)) {
            throw new ConflictResponse("A " + status + " claim cannot be re-settled");
        }
        LocalDate roundDate = roundDate(c, sheet, personId, f.date, f.corrects);
        String grade = PersonController.gradeOn(c, personId, f.date);
        Late late = Late.of(c, sheet);
        BigDecimal due = dueOf(liveDue(c, sheet, grade, f.amount, f.date, roundDate, claimId), f.amount,
                lateStatus("OPEN", waived(c, sheet, claimId)), f.date,
                late.lateFrom(grade, f.date, dueBy), roundDate, late);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET due = ? WHERE id = ? AND sheet_id = ? AND status = 'SETTLED'")) {
            ps.setBigDecimal(1, due);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Audit.change("CLAIM_RESETTLED", sheet, user, "person=" + personName,
                "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date, "number=" + number,
                "old=" + (oldDue == null ? "n/a" : oldDue.setScale(2).toPlainString()),
                "new=" + (due == null ? "n/a" : due.setScale(2).toPlainString()));
        PersonController.notifyWatchers(c, sheet, user, personId, personName, number);
        log(c, sheet, claimId, "SETTLED", user);
        Rollup.audit(c, sheet, user, before);
        return withLog(c, sheet, withStated(claim(claimId, personId, f.amount, f.date, f.note, "SETTLED", number, due,
                openedBy, f.corrects, dueBy), stated, statedDue));
    }

    /**
     * Adds a line to a DRAFT claim inside the caller's transaction: the claim's amount becomes the sum
     * of its lines' quantity times unit amount. Adding a line counts as editing the claim, so it is
     * refused like an edit (not a DRAFT, due inside a closed period, locked by another user, a
     * correction) and the user becomes the claim's last editor. Writes CLAIM_LINE_ADDED naming the
     * claim with its new amount and ending with the line.
     */
    private static Map<String, Object> addLine(Connection c, String sheet, String user, long claimId, String label,
            int qty, BigDecimal unit) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        String personName;
        LocalDate date;
        String number;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.status, cl.claim_date, cl.number, cl.corrects, cl.due_by, cl.locked_by "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                String status = rs.getString(2);
                date = rs.getDate(3).toLocalDate();
                number = rs.getString(4);
                if (!"DRAFT".equals(status)) {
                    throw new ConflictResponse("A " + status + " claim takes no lines", Map.of("reason", "NOT_EDITABLE"));
                }
                PeriodController.refuseIfClosed(c, sheet, rs.getDate(6).toLocalDate());
                refuseLockedByOther(rs.getString(7), user);
                if (rs.getString(5) != null) {
                    throw new BadRequestResponse("A correction takes no lines");
                }
            }
        }
        BigDecimal amount = linesTotal(c, sheet, claimId).add(unit.multiply(BigDecimal.valueOf(qty))).setScale(2);
        if (amount.compareTo(MAX_AMOUNT) > 0) {
            throw new BadRequestResponse("The amount is too large");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, label);
            ps.setInt(4, qty);
            ps.setBigDecimal(5, unit);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, user);
            ps.setLong(3, claimId);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        List<String> fields = new ArrayList<>(List.of("person=" + personName,
                "amount=" + amount.toPlainString(), "date=" + date));
        if (number != null) {
            fields.add("number=" + number);
        }
        fields.add("label=" + label);
        fields.add("qty=" + qty);
        fields.add("unit=" + unit.toPlainString());
        Audit.change("CLAIM_LINE_ADDED", sheet, user, fields.toArray(String[]::new));
        Rollup.audit(c, sheet, user, before);
        return read(c, sheet, claimId);
    }

    /** The sum of a claim's lines' quantity times unit amount; null when it has no lines. */
    private static BigDecimal linesTotalOrNull(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*), COALESCE(SUM(qty * unit), 0) FROM claim_line WHERE sheet_id = ? AND claim_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 0 ? null : rs.getBigDecimal(2).setScale(2);
            }
        }
    }

    private static BigDecimal linesTotal(Connection c, String sheet, long claimId) throws SQLException {
        BigDecimal total = linesTotalOrNull(c, sheet, claimId);
        return total == null ? BigDecimal.ZERO.setScale(2) : total;
    }

    /**
     * Adds a comment to a claim inside the caller's transaction, kept with the user and the sheet's
     * today. Writes COMMENT_ADDED naming the claim and ending with the text.
     */
    private static Map<String, Object> comment(Connection c, String sheet, String user, long claimId, String commentText)
            throws SQLException {
        String personName;
        Fields f;
        String number;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.note, cl.number, cl.corrects "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(6));
                number = rs.getString(5);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, user);
            ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(5, commentText);
            ps.executeUpdate();
        }
        List<String> fields = new ArrayList<>(List.of("person=" + personName,
                "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date));
        if (number != null) {
            fields.add("number=" + number);
        }
        fields.add("text=" + commentText);
        Audit.change("COMMENT_ADDED", sheet, user, fields.toArray(String[]::new));
        return read(c, sheet, claimId);
    }

    /** The statuses a claim's late charge may be waived in. */
    private static final Set<String> WAIVABLE = Set.of("OPEN", "PENDING");

    /**
     * A steward waives an OPEN or PENDING claim's late charge inside the caller's transaction: from then
     * on it bears no late charge, whatever its overdue state. Refuses anyone but a steward, a claim in
     * any other status and one already waived. Writes CLAIM_WAIVED naming the claim.
     */
    private static Map<String, Object> waive(Connection c, String sheet, String user, long claimId)
            throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        String personName;
        Fields f;
        String status;
        String number;
        boolean waived;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.corrects, cl.waived "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(7));
                status = rs.getString(5);
                number = rs.getString(6);
                waived = rs.getBoolean(8);
            }
        }
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("Only a steward can waive a claim's late charge", Map.of("reason", "NOT_STEWARD"));
        }
        if (!WAIVABLE.contains(status)) {
            throw new ConflictResponse("A " + status + " claim's late charge cannot be waived");
        }
        if (waived) {
            throw new ConflictResponse("The claim's late charge is already waived", Map.of("reason", "ALREADY_WAIVED"));
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET waived = TRUE WHERE id = ? AND sheet_id = ? AND status = ? AND NOT waived")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            ps.setString(3, status);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        audit("CLAIM_WAIVED", sheet, user, personName, f, number);
        Rollup.audit(c, sheet, user, before);
        return read(c, sheet, claimId);
    }

    /** The statuses a claim may be held or released in. */
    private static final Set<String> HOLDABLE = Set.of("OPEN", "PENDING");

    /**
     * Holds an OPEN or PENDING claim, or releases a held one, inside the caller's transaction. A held
     * claim still counts in every total; the hold changes no figure. Refuses a claim in any other status. Writes CLAIM_HELD or CLAIM_RELEASED naming the claim.
     */
    private static void toggleHold(Connection c, String sheet, String user, long claimId) throws SQLException {
        String personName;
        Fields f;
        String status;
        String number;
        boolean held;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.corrects, cl.held "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(7));
                status = rs.getString(5);
                number = rs.getString(6);
                held = rs.getBoolean(8);
            }
        }
        if (!HOLDABLE.contains(status)) {
            throw new ConflictResponse("A " + status + " claim cannot be " + (held ? "released" : "held"),
                    Map.of("reason", "NOT_HOLDABLE"));
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ? AND status = ? AND held = ?")) {
            ps.setBoolean(1, !held);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setString(4, status);
            ps.setBoolean(5, held);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        audit(held ? "CLAIM_RELEASED" : "CLAIM_HELD", sheet, user, personName, f, number);
    }

    /** Whether a claim's late charge is waived. */
    static boolean waived(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT waived FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * The status a claim's late charge is judged by (see {@link #withLate}): a waived claim's is
     * {@code WAIVED}, which bears none; any other claim's is its own.
     */
    static String lateStatus(String status, boolean waived) {
        return waived ? "WAIVED" : status;
    }

    /** A share as typed: a percent with up to two decimals. */
    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    /** The statuses a claim cannot be shared in. */
    private static final Set<String> NOT_SHAREABLE = Set.of("SETTLED", "VOID", "DELETED");

    /**
     * Shares a claim with another person on the sheet at {@code share} percent, inside the caller's
     * transaction, and writes CLAIM_SHARED naming the claim. Refuses a SETTLED, VOID or DELETED claim,
     * the claim's own person, a person already holding a share of it, and shares totalling more than 100.00.
     */
    private static void share(Connection c, String sheet, String user, long claimId, long withId, BigDecimal share)
            throws SQLException {
        String personName;
        long ownerId;
        Fields f;
        String status;
        String number;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.corrects, cl.person_id "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(7));
                status = rs.getString(5);
                number = rs.getString(6);
                ownerId = rs.getLong(8);
            }
        }
        if (NOT_SHAREABLE.contains(status)) {
            throw new ConflictResponse("A " + status + " claim cannot be shared");
        }
        if (withId == ownerId) {
            throw new ConflictResponse("A claim cannot be shared with its own person");
        }
        String withName = personName(c, sheet, withId);
        BigDecimal total = share;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, share FROM claim_share WHERE claim_id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getLong(1) == withId) {
                        throw new ConflictResponse(withName + " already holds a share of the claim");
                    }
                    total = total.add(rs.getBigDecimal(2));
                }
            }
        }
        if (total.compareTo(HUNDRED) > 0) {
            throw new ConflictResponse("The shares would total more than 100.00");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_share (sheet_id, claim_id, person_id, share) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setLong(3, withId);
            ps.setBigDecimal(4, share);
            ps.executeUpdate();
        }
        Audit.change("CLAIM_SHARED", sheet, user, withNumber(number,
                List.of("person=" + personName, "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date),
                "with=" + withName, "share=" + share.toPlainString()));
    }

    /** Each claim's shares on the sheet, in the order they were made: {personId, name, share}. */
    static Map<Long, List<Map<String, Object>>> shares(Connection c, String sheet) throws SQLException {
        Map<Long, List<Map<String, Object>>> all = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.claim_id, s.person_id, p.name, s.share FROM claim_share s JOIN person p ON p.id = s.person_id "
                        + "WHERE s.sheet_id = ? ORDER BY s.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("personId", rs.getLong(2));
                    m.put("name", rs.getString(3));
                    m.put("share", rs.getBigDecimal(4).setScale(2).toPlainString());
                    all.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(m);
                }
            }
        }
        return all;
    }

    /** The statuses a claim may be reminded in. */
    private static final Set<String> REMINDABLE = Set.of("OPEN", "PENDING");

    /**
     * Reminds an OPEN or PENDING claim inside the caller's transaction, once per sheet-today: its
     * reminded date becomes the sheet's today. Writes REMIND naming the claim, then ESCALATE when the
     * sheet has an escalation gap, the previous reminder was at least that many days before today and
     * the claim was never escalated before.
     */
    private static Map<String, Object> remind(Connection c, String sheet, String user, long claimId)
            throws SQLException {
        String personName;
        Fields f;
        String status;
        String number;
        Date remindedOn;
        boolean escalated;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.corrects, cl.reminded_on, cl.escalated "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(7));
                status = rs.getString(5);
                number = rs.getString(6);
                remindedOn = rs.getDate(8);
                escalated = rs.getBoolean(9);
            }
        }
        if (!REMINDABLE.contains(status)) {
            throw new ConflictResponse("A " + status + " claim cannot be reminded");
        }
        LocalDate today = SheetController.today(c, sheet);
        if (remindedOn != null && remindedOn.toLocalDate().equals(today)) {
            throw new ConflictResponse("The claim was already reminded today");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET reminded_on = ? WHERE id = ? AND sheet_id = ? AND status = ? "
                        + "AND (reminded_on IS NULL OR reminded_on <> ?)")) {
            ps.setDate(1, Date.valueOf(today));
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setString(4, status);
            ps.setDate(5, Date.valueOf(today));
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        audit("REMIND", sheet, user, personName, f, number);
        Integer gap = SettingsController.escalateAfter(c, sheet);
        if (gap != null && !escalated && remindedOn != null
                && !remindedOn.toLocalDate().plusDays(gap).isAfter(today)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET escalated = TRUE WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            audit("ESCALATE", sheet, user, personName, f, number);
        }
        return read(c, sheet, claimId);
    }

    /** The statuses whose claims take no more proofs. */
    private static final Set<String> NO_PROOFS = Set.of("SETTLED", "VOID");

    /** A claim's proofs count. */
    private static int proofs(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proofs FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** The kinds a proof may have; one added without a kind is a receipt. */
    static final List<String> PROOF_KINDS = List.of("receipt", "photo");

    /** A claim's proofs count by kind: {receipt, photo}. */
    private static Map<String, Integer> proofsByKind(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT proofs, proof_photos FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                int all = 0;
                int photos = 0;
                if (rs.next()) {
                    all = rs.getInt(1);
                    photos = rs.getInt(2);
                }
                return Map.of("receipt", all - photos, "photo", photos);
            }
        }
    }

    /**
     * Raises a claim's proofs count by one, of a kind (blank: none chosen, a receipt), inside the
     * caller's transaction; refuses an unknown kind, a SETTLED or VOID claim and one dated inside a
     * closed period. Writes CLAIM_PROOF_ADDED ending with the new count, then the kind when one was chosen.
     */
    private static Map<String, Object> addProof(Connection c, String sheet, String user, long claimId, String kind)
            throws SQLException {
        if (!kind.isEmpty() && !PROOF_KINDS.contains(kind)) {
            throw new BadRequestResponse("A proof is a receipt or a photo");
        }
        String personName;
        Fields f;
        String status;
        String number;
        int proofs;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.corrects, cl.proofs "
                        + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personName = rs.getString(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(7));
                status = rs.getString(5);
                number = rs.getString(6);
                proofs = rs.getInt(8);
            }
        }
        PeriodController.refuseIfClosed(c, sheet, storedDueBy(c, sheet, claimId));
        if (NO_PROOFS.contains(status)) {
            throw new ConflictResponse("A " + status + " claim takes no more proofs");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET proofs = proofs + 1, proof_photos = proof_photos + ? "
                        + "WHERE id = ? AND sheet_id = ? AND status = ?")) {
            ps.setInt(1, "photo".equals(kind) ? 1 : 0);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setString(4, status);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        List<String> fields = new ArrayList<>(List.of("person=" + personName,
                "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date));
        if (number != null) {
            fields.add("number=" + number);
        }
        fields.add("proofs=" + (proofs + 1));
        if (!kind.isEmpty()) {
            fields.add("kind=" + kind);
        }
        Audit.change("CLAIM_PROOF_ADDED", sheet, user, fields.toArray(String[]::new));
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return withLog(c, sheet, claim(rs));
            }
        }
    }

    /**
     * Writes a line of a claim's status log, inside the caller's transaction, once the claim has its
     * new status: the status, who moved it, the sheet's today, and the claim's due as it shows now.
     */
    private static void log(Connection c, String sheet, long claimId, String status, String user) throws SQLException {
        BigDecimal due = shownDue(c, sheet, claimId);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(6, due == null ? "n/a" : due.setScale(2).toPlainString());
            ps.executeUpdate();
        }
    }

    /**
     * A claim's due as the screen shows it: the due fixed when it was settled, otherwise the figure its
     * person's last statement bound it to, otherwise its live figure; with
     * its late charge on top. Null when it is n/a.
     */
    private static BigDecimal shownDue(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, cl.amount, cl.claim_date, cl.due, cl.stated, cl.stated_due, cl.status, "
                        + ROUND_DATE + ", cl.due_by, " + Rollup.DEFERRED_SQL + ", cl.waived FROM claim cl WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String status = rs.getString(7);
                LocalDate date = rs.getDate(3).toLocalDate();
                LocalDate roundDate = rs.getDate(8).toLocalDate();
                BigDecimal fixed = rs.getBigDecimal(4);
                if (fixed != null) {
                    return fixed;
                }
                // A statement binds the due as shown, late charge included.
                if (rs.getBoolean(5)) {
                    return rs.getBigDecimal(6);
                }
                String grade = PersonController.gradeOn(c, rs.getLong(1), date);
                BigDecimal figure = liveDue(c, sheet, grade, rs.getBigDecimal(2), date, roundDate, claimId);
                Late late = Late.of(c, sheet);
                // A deferred claim is not overdue: it gains no late charge (it is still floored).
                return dueOf(figure, rs.getBigDecimal(2), rs.getBoolean(10) ? "DEFERRED" : lateStatus(status, rs.getBoolean(11)), date,
                        late.lateFrom(grade, date, rs.getDate(9).toLocalDate()), roundDate, late);
            }
        }
    }

    /** One claim with its status log ({@code log}: its lines, oldest first). */
    static Map<String, Object> withLog(Connection c, String sheet, Map<String, Object> claim) throws SQLException {
        withLogs(c, sheet, List.of(claim));
        return claim;
    }

    /** Puts on each claim of the sheet its status log ({@code log}: its lines, oldest first), its deferred-until date ({@code deferredUntil}, null when never deferred) and its proofs count ({@code proofs}). */
    static void withLogs(Connection c, String sheet, List<Map<String, Object>> claims) throws SQLException {
        Map<Long, List<String>> logs = new java.util.HashMap<>();
        // Each claim's review day: the sheet's today its last REVIEW log line was written.
        Map<Long, String> reviewOn = new java.util.HashMap<>();
        // Each claim's pending day: the sheet's today its last PENDING log line was written.
        Map<Long, String> pendingOn = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, on_date, due FROM claim_log WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if ("REVIEW".equals(rs.getString(2))) {
                        reviewOn.put(rs.getLong(1), rs.getDate(4).toLocalDate().toString());
                    }
                    if ("PENDING".equals(rs.getString(2))) {
                        pendingOn.put(rs.getLong(1), rs.getDate(4).toLocalDate().toString());
                    }
                    logs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " by "
                            + rs.getString(3) + " on " + rs.getDate(4).toLocalDate() + " due=" + rs.getString(5));
                }
            }
        }
        // Each claim's comments, oldest first.
        Map<Long, List<String>> comments = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, on_date, text FROM claim_comment WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    comments.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " on "
                            + rs.getDate(3).toLocalDate() + ": " + rs.getString(4));
                }
            }
        }
        // Each claim's lines, oldest first, as <label> <qty> x <unit>.
        Map<Long, List<String>> lines = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " "
                            + rs.getInt(3) + " x " + rs.getBigDecimal(4).setScale(2).toPlainString());
                }
            }
        }
        // Each claim's deferred-until date (null when never deferred) and proofs count.
        Map<Long, String> deferred = new java.util.HashMap<>();
        Map<Long, Integer> proofs = new java.util.HashMap<>();
        Map<Long, Integer> photos = new java.util.HashMap<>();
        Map<Long, String> splitFrom = new java.util.HashMap<>();
        Map<Long, String> lockedBy = new java.util.HashMap<>();
        java.util.Set<Long> late = new java.util.HashSet<>();
        java.util.Set<Long> waivedIds = new java.util.HashSet<>();
        java.util.Set<Long> heldIds = new java.util.HashSet<>();
        Map<Long, String> reminded = new java.util.HashMap<>();
        Map<Long, String> refs = new java.util.HashMap<>();
        Map<Long, String> tagsOf = new java.util.HashMap<>();
        Map<Long, String> assignees = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, deferred_until, proofs, split_from, locked_by, late_entry, reminded_on, ext_ref, tags, waived, proof_photos, held, review_assignee FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date until = rs.getDate(2);
                    if (until != null) {
                        deferred.put(rs.getLong(1), until.toLocalDate().toString());
                    }
                    proofs.put(rs.getLong(1), rs.getInt(3));
                    photos.put(rs.getLong(1), rs.getInt(11));
                    if (rs.getString(4) != null) {
                        splitFrom.put(rs.getLong(1), rs.getString(4));
                    }
                    if (rs.getString(5) != null) {
                        lockedBy.put(rs.getLong(1), rs.getString(5));
                    }
                    if (rs.getBoolean(6)) {
                        late.add(rs.getLong(1));
                    }
                    if (rs.getBoolean(10)) {
                        waivedIds.add(rs.getLong(1));
                    }
                    if (rs.getBoolean(12)) {
                        heldIds.add(rs.getLong(1));
                    }
                    java.sql.Date remindedOn = rs.getDate(7);
                    if (remindedOn != null) {
                        reminded.put(rs.getLong(1), remindedOn.toLocalDate().toString());
                    }
                    if (rs.getString(8) != null) {
                        refs.put(rs.getLong(1), rs.getString(8));
                    }
                    if (rs.getString(9) != null) {
                        tagsOf.put(rs.getLong(1), rs.getString(9));
                    }
                    if (rs.getString(13) != null) {
                        assignees.put(rs.getLong(1), rs.getString(13));
                    }
                }
            }
        }
        Map<Long, List<Map<String, Object>>> shares = shares(c, sheet);
        for (Map<String, Object> claim : claims) {
            claim.put("shares", shares.getOrDefault((Long) claim.get("id"), List.of()));
            claim.put("log", logs.getOrDefault((Long) claim.get("id"), List.of()));
            claim.put("comments", comments.getOrDefault((Long) claim.get("id"), List.of()));
            claim.put("lines", lines.getOrDefault((Long) claim.get("id"), List.of()));
            claim.put("deferredUntil", deferred.get((Long) claim.get("id")));
            claim.put("proofs", proofs.getOrDefault((Long) claim.get("id"), 0));
            int photoCount = photos.getOrDefault((Long) claim.get("id"), 0);
            claim.put("proofsByKind", Map.of("receipt", proofs.getOrDefault((Long) claim.get("id"), 0) - photoCount,
                    "photo", photoCount));
            claim.put("splitFrom", splitFrom.get((Long) claim.get("id")));
            claim.put("lockedBy", lockedBy.get((Long) claim.get("id")));
            claim.put("lateEntry", late.contains((Long) claim.get("id")));
            claim.put("waived", waivedIds.contains((Long) claim.get("id")));
            claim.put("held", heldIds.contains((Long) claim.get("id")));
            claim.put("reminded", reminded.get((Long) claim.get("id")));
            claim.put("reviewOn", reviewOn.get((Long) claim.get("id")));
            claim.put("pendingOn", pendingOn.get((Long) claim.get("id")));
            claim.put("ref", refs.get((Long) claim.get("id")));
            claim.put("reviewAssignee", assignees.get((Long) claim.get("id")));
            String t = tagsOf.get((Long) claim.get("id"));
            claim.put("tags", t == null ? List.of() : List.of(t.split(",")));
        }
    }

    /** The statuses a claim may be moved to another person from. */
    private static final Set<String> MOVABLE = Set.of("DRAFT", "OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reassign {personId} — a steward moves a DRAFT, OPEN or
     * PENDING claim to another person on the sheet. It keeps its date, takes the next number in its
     * sequence (a draft has none), loses any figure a statement bound it to, and lists as its new person's newest claim. Answers the moved claim.
     */
    public static void reassign(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        long toId = id(text(body.get("personId")), "No such person");
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Map<String, Object> moved = move(c, sheet, user, claimId, toId, false);
            c.commit();
            ctx.json(moved);
        }
    }

    /**
     * POST /api/sheets/{id}/claims/reassign {ids, personId} — moves the given claims to one person
     * together. Each is moved in list order (people in list order, newest claim first within a
     * person) by the rules of moving it alone, each in its own transaction with its own audit lines;
     * one that cannot be moved is left as it is. A claim already the person's is moved in place (it
     * lists as their newest). Answers how many were moved and how many were refused.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        long toId = id(text(body.get("personId")), "No such person");
        Object raw = body.get("ids");
        if (!(raw instanceof List<?> given)) {
            throw new BadRequestResponse("The claims are required");
        }
        Set<Long> wanted = new java.util.HashSet<>();
        for (Object o : given) {
            wanted.add(id(text(o), "No such claim"));
        }
        List<Long> ordered = listOrder(sheet, wanted);
        int done = 0;
        int refused = wanted.size() - ordered.size();
        for (long claimId : ordered) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    move(c, sheet, user, claimId, toId, true);
                    c.commit();
                    done++;
                } catch (io.javalin.http.HttpResponseException e) {
                    c.rollback();
                    refused++;
                }
            }
        }
        ctx.json(Map.of("reassigned", done, "refused", refused));
    }

    /**
     * POST /api/sheets/{id}/claims/redate {ids, date} — re-dates the given claims together. Each is
     * re-dated in list order (people in list order, newest claim first within a person) by the rules
     * of re-dating it alone, each in its own transaction with its own audit lines; one that cannot be
     * re-dated is left as it is. Answers how many were re-dated and how many were refused.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        LocalDate newDate;
        try {
            newDate = LocalDate.parse(text(body.get("date")), ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The new date must be yyyy-mm-dd");
        }
        Object raw = body.get("ids");
        if (!(raw instanceof List<?> given)) {
            throw new BadRequestResponse("The claims are required");
        }
        Set<Long> wanted = new java.util.HashSet<>();
        for (Object o : given) {
            wanted.add(id(text(o), "No such claim"));
        }
        List<Long> ordered = listOrder(sheet, wanted);
        int done = 0;
        int refused = wanted.size() - ordered.size();
        for (long claimId : ordered) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    redate(c, sheet, user, claimId, newDate);
                    c.commit();
                    done++;
                } catch (io.javalin.http.HttpResponseException e) {
                    c.rollback();
                    refused++;
                }
            }
        }
        ctx.json(Map.of("redated", done, "refused", refused));
    }

    /**
     * Moves one claim to person {@code toId} inside the caller's transaction, writing CLAIM_REASSIGNED
     * and the rollup; refuses (writing nothing) a move its status, period, user or the person does not
     * allow. {@code sameAllowed}: a claim already the person's is moved in place rather than refused.
     */
    private static Map<String, Object> move(Connection c, String sheet, String user, long claimId, long toId,
            boolean sameAllowed) throws SQLException {
        {
            // Each claim of a bulk move by a viewer, or on an archived sheet, is refused.
            SheetController.refuseArchived(c, sheet);
            SettingsController.refuseViewer(c, sheet, user);
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!SettingsController.allowed(c, sheet, user, "reassign")) {
                throw new ForbiddenResponse("Your role may not move a claim", Map.of("reason", "NOT_STEWARD"));
            }
            long fromId;
            String fromName;
            Fields f;
            String status;
            String number;
            BigDecimal due;
            String openedBy;
            LocalDate dueBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, cl.due, "
                            + "cl.opened_by, cl.corrects, cl.due_by "
                            + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                            + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    fromId = rs.getLong(1);
                    fromName = rs.getString(2);
                    f = new Fields(rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                            rs.getString(10));
                    status = rs.getString(6);
                    number = rs.getString(7);
                    due = rs.getBigDecimal(8);
                    openedBy = rs.getString(9);
                    dueBy = rs.getDate(11).toLocalDate();
                }
            }
            if (!MOVABLE.contains(status)) {
                throw new ConflictResponse("A " + status + " claim cannot be moved to another person");
            }
            if (toId == fromId && !sameAllowed) {
                throw new BadRequestResponse("The claim is already that person's");
            }
            String toName = personName(c, sheet, toId);
            PeriodController.refuseIfClosed(c, sheet, dueBy);
            PersonController.refuseIfRetired(c, sheet, toId, f.date);
            // A correction names a settled claim of its own person; it must do so for the new one too.
            refuseBadCorrection(c, sheet, toId, f, claimId);
            // A numbered claim takes the next number in the sequence it would be numbered in now; its
            // old number is never used again. A draft has no number and gets none.
            if (number != null) {
                number = nextNumber(c, sheet, dueBy);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ?, number = ?, stated = FALSE, stated_due = NULL, "
                            + "list_seq = NEXT VALUE FOR claim_list_seq "
                            + "WHERE id = ? AND sheet_id = ? AND status = ? AND person_id = ?")) {
                ps.setLong(1, toId);
                ps.setString(2, number);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                ps.setString(5, status);
                ps.setLong(6, fromId);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            // Its new person cannot also hold a share of their own claim.
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM claim_share WHERE claim_id = ? AND sheet_id = ? AND person_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setLong(3, toId);
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("person=" + toName,
                    "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date));
            if (number != null) {
                fields.add("number=" + number);
            }
            fields.add("from=" + fromName);
            fields.add("to=" + toName);
            Audit.change("CLAIM_REASSIGNED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            return withLog(c, sheet, withStated(claim(claimId, toId, f.amount, f.date, f.note, status, number, due,
                    openedBy, f.corrects, dueBy), false, null));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split {amount} — splits an OPEN claim (not deferred, not
     * in a closed period) by a user whose role may open a claim: the claim keeps the rest of its amount
     * and loses any figure a statement bound it to; a new OPEN claim with the split-off amount (more
     * than 0.00 and less than the claim's), the same date and note, no number (it is given one when settled), opened by the
     * user, its due-by fixed now from the terms in force on the sheet's today and split from the original's
     * number, lists as the person's newest claim. Writes CLAIM_SPLIT, CLAIM_OPENED and the rollup.
     * Answers both claims ({@code original}, {@code split}).
     */
    public static void split(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        String amountText = text(body.get("amount"));
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount to split off must have up to two decimals");
        }
        BigDecimal part = new BigDecimal(amountText).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            long newId = split(c, sheet, user, claimId, part);
            c.commit();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("original", read(c, sheet, claimId));
            result.put("split", read(c, sheet, newId));
            ctx.json(result);
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part {amount} — part-settles an OPEN claim: the
     * amount is split off exactly as a split does, and the new claim is settled at once by the user
     * exactly as a settle does (going to PENDING when the clerk limit says so). The four-eyes rules and
     * the proof rule are judged on the original claim, before the split. A split or a settle that would
     * be refused refuses the whole action, writing nothing. Answers both claims ({@code original},
     * {@code split}).
     */
    public static void settlePart(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        String amountText = text(body.get("amount"));
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount to settle must have up to two decimals");
        }
        BigDecimal part = new BigDecimal(amountText).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Audit.hold();
            try {
                SheetController.refuseArchived(c, sheet);
                refuseSettleJudgedOn(c, sheet, user, claimId);
                long newId = split(c, sheet, user, claimId, part);
                changeStatus(c, sheet, user, newId, "settle", TRANSITIONS.get("settle"), "", true);
                c.commit();
                Audit.release();
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("original", read(c, sheet, claimId));
                result.put("split", read(c, sheet, newId));
                ctx.json(result);
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                Audit.discard();
                throw e;
            }
        }
    }

    /**
     * Refuses a part-settle of {@code claimId} by {@code user} by the rules judged on the original
     * claim: the four-eyes rules (its opener and its last editor cannot settle it) and the proof rule
     * (its due as it would be settled now, above the proof threshold, needs its proofs).
     */
    private static void refuseSettleJudgedOn(Connection c, String sheet, String user, long claimId)
            throws SQLException {
        long personId;
        Fields f;
        String status;
        String openedBy;
        String editedBy;
        boolean stated;
        BigDecimal statedDue;
        LocalDate dueBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, amount, claim_date, note, corrects, status, opened_by, edited_by, stated, "
                        + "stated_due, due_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personId = rs.getLong(1);
                f = new Fields(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(5));
                status = rs.getString(6);
                openedBy = rs.getString(7);
                editedBy = rs.getString(8);
                stated = rs.getBoolean(9);
                statedDue = rs.getBigDecimal(10);
                dueBy = rs.getDate(11).toLocalDate();
            }
        }
        if (user.equals(openedBy)) {
            throw new ForbiddenResponse("The user who opened a claim cannot settle it");
        }
        if (user.equals(editedBy)) {
            throw new ForbiddenResponse("The user who last edited a claim cannot settle it");
        }
        String grade = PersonController.gradeOn(c, personId, f.date);
        LocalDate roundDate = roundDate(c, sheet, personId, f.date, f.corrects);
        Late late = Late.of(c, sheet);
        BigDecimal due = stated ? statedDue : dueOf(liveDue(c, sheet, grade, f.amount, f.date, roundDate, claimId),
                f.amount, lateStatus(status, waived(c, sheet, claimId)), f.date, late.lateFrom(grade, f.date, dueBy),
                roundDate, late);
        refuseWithoutProof(c, sheet, claimId, grade, f.date, due);
    }

    /**
     * Refuses settling a claim whose due is above the proof threshold in force on its date while it
     * lacks a proof (or, while the sheet's proof kinds are set, a proof of each listed kind).
     */
    private static void refuseWithoutProof(Connection c, String sheet, long claimId, String grade, LocalDate date,
            BigDecimal due) throws SQLException {
        BigDecimal threshold = SettingsController.history(c, sheet).proofThresholdOf(grade, date);
        if (due != null && threshold != null && due.compareTo(threshold) > 0) {
            if (proofs(c, sheet, claimId) == 0) {
                throw new ConflictResponse("The claim needs a proof before it can be settled",
                        Map.of("reason", "NEEDS_PROOF"));
            }
            Map<String, Integer> byKind = proofsByKind(c, sheet, claimId);
            for (String kind : SettingsController.proofKinds(c, sheet)) {
                if (byKind.getOrDefault(kind, 0) == 0) {
                    throw new ConflictResponse("The claim needs a " + kind + " proof before it can be settled",
                            Map.of("reason", "NEEDS_PROOF_KIND", "kind", kind));
                }
            }
        }
    }

    /**
     * Splits {@code part} off an OPEN claim inside the caller's transaction (see {@link #split(Context)}),
     * writing its audit lines and the rollup; answers the new claim's id.
     */
    private static long split(Connection c, String sheet, String user, long claimId, BigDecimal part)
            throws SQLException {
        {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            long personId;
            String personName;
            Fields f;
            String status;
            String number;
            boolean deferred;
            boolean lateEntry;
            String tags;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, p.name, cl.amount, cl.claim_date, cl.note, cl.status, cl.number, "
                            + "cl.corrects, " + Rollup.DEFERRED_SQL + ", cl.late_entry, cl.tags "
                            + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                            + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    personId = rs.getLong(1);
                    personName = rs.getString(2);
                    f = new Fields(rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                            rs.getString(8));
                    status = rs.getString(6);
                    number = rs.getString(7);
                    deferred = rs.getBoolean(9);
                    lateEntry = rs.getBoolean(10);
                    tags = rs.getString(11);
                }
            }
            SettingsController.refuseViewer(c, sheet, user);
            // The new claim is opened by the user: one whose role may not open a claim cannot split one.
            if (!SettingsController.allowed(c, sheet, user, "open")) {
                throw new ForbiddenResponse("Your role may not open a claim", Map.of("reason", "NOT_ALLOWED"));
            }
            PeriodController.refuseIfClosed(c, sheet, storedDueBy(c, sheet, claimId));
            if (!"OPEN".equals(status)) {
                throw new ConflictResponse("A " + status + " claim cannot be split");
            }
            if (deferred) {
                throw new ConflictResponse("A deferred claim cannot be split", Map.of("reason", "DEFERRED"));
            }
            if (part.signum() <= 0 || part.compareTo(f.amount) >= 0) {
                throw new BadRequestResponse("The amount to split off must be more than 0.00 and less than the claim's");
            }
            BigDecimal rest = f.amount.subtract(part);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL "
                            + "WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setBigDecimal(1, rest);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            int terms = PersonController.claimTerms(c, sheet, personId);
            LocalDate dueBy = HolidayController.addBusinessDays(c, sheet, f.date, terms);
            // The part split off is OPEN: it has no number until it is settled.
            String newNumber = null;
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, status, number, "
                            + "opened_by, split_from, late_entry, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, part);
                ps.setDate(4, Date.valueOf(f.date));
                ps.setString(5, f.note);
                ps.setString(6, f.corrects);
                ps.setDate(7, Date.valueOf(dueBy));
                ps.setString(8, newNumber);
                ps.setString(9, user);
                ps.setString(10, number);
                // A split is judged by the original claim alone: the part split off is a late entry when it is.
                ps.setBoolean(11, lateEntry);
                // The part split off carries the original's tags.
                ps.setString(12, tags);
                ps.setInt(13, terms);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    newId = keys.getLong(1);
                }
            }
            List<String> splitFields = new ArrayList<>(List.of("person=" + personName,
                    "amount=" + rest.toPlainString(), "date=" + f.date));
            if (number != null) {
                splitFields.add("number=" + number);
            }
            splitFields.add("into=" + (newNumber == null ? "" : newNumber));
            Audit.change("CLAIM_SPLIT", sheet, user, splitFields.toArray(new String[0]));
            audit("CLAIM_OPENED", sheet, user, personName, new Fields(part, f.date, f.note, f.corrects), newNumber);
            log(c, sheet, newId, "OPEN", user);
            Rollup.audit(c, sheet, user, before);
            return newId;
        }
    }

    /** One claim of the sheet as the list shows it. */
    private static Map<String, Object> read(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return withLog(c, sheet, claim(rs));
            }
        }
    }

    /**
     * The date a claim rounds by, over claim {@code cl}: the date of the claim it corrects (by number,
     * of the same person) for a correction, otherwise its own date.
     */
    static final String ROUND_DATE = "COALESCE((SELECT oc.claim_date FROM claim oc WHERE oc.sheet_id = cl.sheet_id "
            + "AND oc.person_id = cl.person_id AND oc.number = cl.corrects), cl.claim_date)";

    /** As {@link #ROUND_DATE}, for one claim's date and the number it corrects (null for none). */
    static LocalDate roundDate(Connection c, String sheet, long personId, LocalDate date, String corrects)
            throws SQLException {
        if (corrects == null) {
            return date;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_date FROM claim WHERE sheet_id = ? AND person_id = ? AND number = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, corrects);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : date;
            }
        }
    }

    /**
     * How a claim rounds its live figures, by the date it rounds by (see {@link #ROUND_DATE}): half up
     * when that date is before the policy date, half to even on or after it.
     */
    static RoundingMode rounding(LocalDate policyDate, LocalDate roundDate) {
        return roundDate.isBefore(policyDate) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
    }

    /**
     * How a claim rounds its live figures: by the sheet's rounding mode in force on the date it rounds by,
     * or, with none in force then, as the policy date says.
     */
    static RoundingMode rounding(SettingsController.History settings, LocalDate policyDate, LocalDate roundDate) {
        RoundingMode set = settings.rounding(roundDate);
        return set != null ? set : rounding(policyDate, roundDate);
    }

    /**
     * A claim's rate figure: amount × the grade's rate on its date, rounded as the policy date says for
     * {@code roundDate}; null with no rate. It is not floored: the floor is applied to it first, before the
     * late charge (see {@link #dueOf}).
     */
    static BigDecimal liveDue(Connection c, String sheet, String grade, BigDecimal amount, LocalDate date,
            LocalDate roundDate, long claim) throws SQLException {
        return liveDue(pct(c, sheet, grade, date, claim), amount,
                rounding(SettingsController.history(c, sheet), SettingsController.policyDate(c, sheet), roundDate));
    }

    /** As {@link #liveDue(Connection, String, String, BigDecimal, LocalDate, LocalDate, long)}, from the rate and rounding. */
    static BigDecimal liveDue(BigDecimal pct, BigDecimal amount, RoundingMode mode) {
        if (pct == null) {
            return null;
        }
        return amount.multiply(pct).movePointLeft(2).setScale(2, mode);
    }

    /**
     * A claim's live due from its (unfixed) figure — its rate figure, or the one a statement bound it to:
     * the greater of the floor in force on its date and the figure, plus the late charge worked out on
     * that floored figure (see {@link #withLate}). A correction (amount below zero) gains neither floor nor charge; n/a stays n/a.
     */
    static BigDecimal dueOf(BigDecimal figure, BigDecimal amount, String status, LocalDate date, LocalDate dueBy,
            LocalDate roundDate, Late late) {
        if (figure == null || amount.signum() < 0) {
            return figure;
        }
        return withLate(floored(figure, late.floor(date)), status, date, dueBy, roundDate, late);
    }

    /** What a late charge needs to know of the sheet: its today, its dated settings and policy date. */
    record Late(LocalDate today, SettingsController.History settings, LocalDate policyDate) {
        static Late of(Connection c, String sheet) throws SQLException {
            return new Late(SheetController.today(c, sheet),
                    SettingsController.history(c, sheet), SettingsController.policyDate(c, sheet));
        }

        /** The late percent in force on a date (a late-charge boundary). */
        BigDecimal pct(LocalDate on) {
            return settings.latePct(on);
        }

        /**
         * The date a claim's lateness is counted from: its due-by plus the grace days of the grade its
         * person has on the claim's date, in force on that date (none: the due-by itself). The claim is
         * overdue once this is before today, and its late charge's 30-day boundaries are counted from it.
         */
        LocalDate lateFrom(String grade, LocalDate claimDate, LocalDate dueBy) {
            return dueBy.plusDays(settings.graceOf(grade, claimDate));
        }

        /** The floor in force on a claim's date. */
        BigDecimal floor(LocalDate claimDate) {
            return settings.floor(claimDate);
        }

        /** How a claim rounding by {@code roundDate} rounds. */
        RoundingMode rounding(LocalDate roundDate) {
            return ClaimController.rounding(settings, policyDate, roundDate);
        }
    }

    /**
     * A claim's figure with its late charge on top: an OPEN or PENDING claim whose due-by (fixed when it was
     * created; given here plus its grade's grace, see {@link Late#lateFrom}) is before today gains, for each full 30 days it is overdue, the late percent in force on
     * that boundary date (the due-by plus 30, 60, 90 ... days) of the figure plus the charges of the boundaries
     * before it (compounding), each charge rounded as the
     * policy date says for {@code roundDate}, and the charges added up; a boundary whose percent is 0.00
     * adds nothing. A figure that is n/a stays n/a; a correction's (at or below zero) gains no late charge.
     */
    static BigDecimal withLate(BigDecimal figure, String status, LocalDate date, LocalDate dueBy, LocalDate roundDate,
            Late late) {
        if (figure == null || figure.signum() <= 0 || !("OPEN".equals(status) || "PENDING".equals(status))) {
            return figure;
        }
        if (!dueBy.isBefore(late.today())) {
            return figure;
        }
        long periods = java.time.temporal.ChronoUnit.DAYS.between(dueBy, late.today()) / 30;
        RoundingMode mode = late.rounding(roundDate);
        BigDecimal total = figure;
        for (long k = 1; k <= periods; k++) {
            BigDecimal pct = late.pct(dueBy.plusDays(30 * k));
            if (pct.signum() == 0) {
                continue;
            }
            total = total.add(total.multiply(pct).movePointLeft(2).setScale(2, mode));
        }
        return total;
    }

    /** A live figure raised to the floor; null (n/a) stays null. */
    static BigDecimal floored(BigDecimal due, BigDecimal floor) {
        return due == null || due.compareTo(floor) >= 0 ? due : floor.setScale(2);
    }

    /**
     * The rate of a grade in force on a date: the one with the latest from-date on or before it (a
     * rate with no from-date applies from the beginning of time), or null when none applies — also when
     * that rate's to-date is before the date.
     */
    static BigDecimal pct(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        return pct(c, sheet, grade, date, null);
    }

    /**
     * The rate a claim uses ({@code claim} its id): as {@link #pct(Connection, String, String, LocalDate)},
     * among the rate versions the claim may use — a forward-only one (saved with a from-date on or after
     * the sheet's today) only by a claim added after it was saved. A null claim: the rate in force,
     * without regard to forward-only rates.
     */
    static BigDecimal pct(Connection c, String sheet, String grade, LocalDate date, Long claim) throws SQLException {
        return Rollup.pct(Rollup.rates(c, sheet), grade, date, claim);
    }

    /**
     * Takes the next number for a claim being settled or approved whose due-by is {@code date}. While the sheet's period
     * numbering is on (a from-date on or before the sheet's today) it is the next in the claim's
     * period, {@code <period name>-<n>}, or {@code X-<n>} for a claim in no period; otherwise the next
     * in the fiscal year of its due-by across the sheet's tree, {@code FY<yyyy>-<n>}. The updates lock their rows until the transaction ends, so claims opened at the
     * same moment get consecutive numbers, and a rolled-back opening gives its number back.
     */
    static String nextNumber(Connection c, String sheet, LocalDate date) throws SQLException {
        LocalDate from = SettingsController.periodNumberingFrom(c, sheet);
        if (from != null && !SheetController.today(c, sheet).isBefore(from)) {
            // Lock the sheet row first, so two first openings in a period do not race for its sequence.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            String seq = "X";
            String prefix = "X";
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ? ORDER BY from_date LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.setDate(3, Date.valueOf(date));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        seq = Long.toString(rs.getLong(1));
                        prefix = rs.getString(2);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_number_seq t USING (VALUES (CAST(? AS VARCHAR(200)), CAST(? AS VARCHAR(40)))) s (sheet_id, seq) "
                            + "ON t.sheet_id = s.sheet_id AND t.seq = s.seq "
                            + "WHEN MATCHED THEN UPDATE SET t.last = t.last + 1 "
                            + "WHEN NOT MATCHED THEN INSERT (sheet_id, seq, last) VALUES (s.sheet_id, s.seq, 1)")) {
                ps.setString(1, sheet);
                ps.setString(2, seq);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last FROM claim_number_seq WHERE sheet_id = ? AND seq = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, seq);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return prefix + "-" + rs.getLong(1);
                }
            }
        }
        // The sheet-wide sequence restarts each fiscal year (named by the calendar year its first day
        // falls in, from this sheet's fiscal start month) and is shared by the sheet's whole tree: the
        // next after the last given in that fiscal year on any of its sheets.
        int startMonth = SettingsController.fiscalStartMonth(c, sheet);
        int fy = date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1;
        java.util.TreeSet<String> tree = treeOf(c, sheet);
        long last = 0;
        boolean found = false;
        // Every sheet of the tree locked, in id order, so two openings in one tree take consecutive numbers.
        for (String at : tree) {
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, at);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && at.equals(sheet)) {
                        found = true;
                    }
                }
            }
        }
        if (!found) {
            throw new NotFoundResponse("No such sheet");
        }
        for (String at : tree) {
            try (PreparedStatement ps = c.prepareStatement("SELECT last FROM claim_number_fy WHERE sheet_id = ? AND fy = ?")) {
                ps.setString(1, at);
                ps.setInt(2, fy);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = Math.max(last, rs.getLong(1));
                    }
                }
            }
        }
        long next = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_number_fy t USING (VALUES (CAST(? AS VARCHAR(200)), CAST(? AS INT))) s (sheet_id, fy) "
                        + "ON t.sheet_id = s.sheet_id AND t.fy = s.fy "
                        + "WHEN MATCHED THEN UPDATE SET t.last = ? "
                        + "WHEN NOT MATCHED THEN INSERT (sheet_id, fy, last) VALUES (s.sheet_id, s.fy, ?)")) {
            ps.setString(1, sheet);
            ps.setInt(2, fy);
            ps.setLong(3, next);
            ps.setLong(4, next);
            ps.executeUpdate();
        }
        return "FY" + fy + "-" + next;
    }

    /**
     * The sheets of the sheet's tree: its topmost ancestor (following parents, stopping at a loop)
     * and every sheet below it, the sheet itself included.
     */
    static java.util.TreeSet<String> treeOf(Connection c, String sheet) throws SQLException {
        java.util.Set<String> up = new java.util.HashSet<>();
        String root = sheet;
        up.add(root);
        for (String p = RateController.parentOf(c, root); p != null && up.add(p); p = RateController.parentOf(c, p)) {
            root = p;
        }
        java.util.TreeSet<String> tree = new java.util.TreeSet<>();
        tree.add(root);
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>();
        todo.add(root);
        while (!todo.isEmpty()) {
            String at = todo.poll();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
                ps.setString(1, at);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (tree.add(rs.getString(1))) {
                            todo.add(rs.getString(1));
                        }
                    }
                }
            }
        }
        tree.add(sheet);
        return tree;
    }

    /** A claim's fields; {@code corrects} is the number of the claim a correction corrects, null for any other. */
    record Fields(BigDecimal amount, LocalDate date, String note, String corrects) {
    }

    /**
     * Refuses a correction (a negative amount) whose {@code corrects} does not name, by number, a
     * SETTLED claim of the same person.
     */
    static void refuseBadCorrection(Connection c, String sheet, long personId, Fields f) throws SQLException {
        refuseBadCorrection(c, sheet, personId, f, null);
    }

    /**
     * As {@link #refuseBadCorrection(Connection, String, long, Fields)}, and refuses a correction larger
     * than what remains of its target: the target's amount less the corrections already made against it
     * (VOID and DELETED ones left out, and claim {@code selfId}, the one being edited, if any).
     */
    static void refuseBadCorrection(Connection c, String sheet, long personId, Fields f, Long selfId) throws SQLException {
        if (f.corrects == null) {
            return;
        }
        BigDecimal target;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? AND number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, f.corrects);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("A correction must name a SETTLED claim of the same person");
                }
                target = rs.getBigDecimal(1);
            }
        }
        BigDecimal corrected;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM claim WHERE sheet_id = ? AND person_id = ? AND corrects = ? "
                        + "AND status NOT IN ('VOID', 'DELETED') AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, f.corrects);
            ps.setLong(4, selfId == null ? -1L : selfId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                corrected = rs.getBigDecimal(1).negate();
            }
        }
        BigDecimal remaining = target.subtract(corrected);
        if (f.amount.negate().compareTo(remaining) > 0) {
            throw new BadRequestResponse("A correction may not exceed what remains of the claim it corrects ("
                    + remaining.setScale(2).toPlainString() + ")",
                    Map.of("reason", "CORRECTION_EXCEEDS_REMAINING", "remaining", remaining.setScale(2).toPlainString()));
        }
    }

    private static Fields fields(Context ctx, Connection c, String sheet) throws SQLException {
        return fields(ctx.bodyAsClass(Map.class), c, sheet);
    }

    /** A claim's amount, date and note as given; a blank date is the sheet's entry date while set, else its today. Refuses bad values. */
    static Fields fields(Map<?, ?> body, Connection c, String sheet) throws SQLException {
        String amountText = text(body.get("amount"));
        if (amountText.isEmpty()) {
            throw new BadRequestResponse("An amount is required");
        }
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount must have up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        if (amount.abs().compareTo(MAX_AMOUNT) > 0) {
            throw new BadRequestResponse("The amount is too large");
        }
        String dateText = text(body.get("date"));
        LocalDate date;
        if (dateText.isEmpty()) {
            date = SettingsController.claimDefaultDate(c, sheet);
        } else {
            try {
                date = LocalDate.parse(dateText, ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The date must be yyyy-mm-dd");
            }
        }
        String note = text(body.get("note"));
        if (note.length() > 2000) {
            throw new BadRequestResponse("The note is too long");
        }
        // A negative amount is a correction: it names the number of the claim it corrects; no other claim does.
        String correctsText = text(body.get("corrects"));
        String corrects = null;
        if (!correctsText.isEmpty()) {
            if (correctsText.length() > 220) {
                throw new BadRequestResponse("A correction names a claim by its number");
            }
            corrects = correctsText;
        }
        if (amount.signum() < 0 && corrects == null) {
            throw new BadRequestResponse("A negative amount must name the claim it corrects");
        }
        if (amount.signum() >= 0 && corrects != null) {
            throw new BadRequestResponse("Only a negative amount corrects a claim");
        }
        return new Fields(amount, date, note, corrects);
    }

    /** A claim's external reference as given, surrounding spaces removed; null when blank. Refuses a too long one. */
    static String ref(Map<?, ?> body) {
        String ref = text(body.get("ref"));
        if (ref.isEmpty()) {
            return null;
        }
        if (ref.length() > 200) {
            throw new BadRequestResponse("The reference is too long");
        }
        return ref;
    }

    /**
     * A claim's tags as given (comma separated): each trimmed and lower-cased, blanks and repeats
     * dropped, sorted and joined by commas; null when there are none. Refuses a too long one.
     */
    static String tags(Map<?, ?> body) {
        java.util.TreeSet<String> set = new java.util.TreeSet<>();
        for (String part : text(body.get("tags")).split(",")) {
            String tag = part.trim().toLowerCase(java.util.Locale.ROOT);
            if (tag.isEmpty()) {
                continue;
            }
            if (tag.length() > 200) {
                throw new BadRequestResponse("A tag is too long");
            }
            set.add(tag);
        }
        String joined = String.join(",", set);
        if (joined.length() > 1000) {
            throw new BadRequestResponse("The tags are too long");
        }
        return set.isEmpty() ? null : joined;
    }

    /** Records the tags (as {@link #tags(Map)} gives them) as used on the sheet. */
    static void useTags(Connection c, String sheet, String tags) throws SQLException {
        if (tags == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_tag_used (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
            for (String tag : tags.split(",")) {
                ps.setString(1, sheet);
                ps.setString(2, tag);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** GET /api/sheets/{id}/tags — every tag ever used on the sheet, sorted. */
    public static void usedTags(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<String> tags = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT tag FROM claim_tag_used WHERE sheet_id = ? ORDER BY tag")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tags.add(rs.getString(1));
                }
            }
        }
        ctx.json(tags);
    }

    /** Refuses a reference already used by a claim on the sheet (other than {@code except}), without regard to case. */
    static void refuseUsedRef(Connection c, String sheet, String ref, Long except) throws SQLException {
        if (ref == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND LOWER(ext_ref) = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, ref);
            ps.setLong(3, except == null ? -1 : except);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new BadRequestResponse("The reference " + ref + " is already used on the sheet");
                }
            }
        }
    }

    /** The name of a person on the sheet; refuses a person not on it. */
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

    private static void audit(String event, String sheet, String user, String person, Fields f) {
        audit(event, sheet, user, person, f, null);
    }

    /**
     * An audit line's fields: {@code head}, then {@code number=<number>} when the claim has one (an
     * unsettled claim has none), then {@code tail}.
     */
    private static String[] withNumber(String number, List<String> head, String... tail) {
        List<String> fields = new ArrayList<>(head);
        if (number != null) {
            fields.add("number=" + number);
        }
        fields.addAll(List.of(tail));
        return fields.toArray(new String[0]);
    }

    /** A claim's audit line; one about a claim with a number ends with it. */
    private static void audit(String event, String sheet, String user, String person, Fields f, String number) {
        if (number == null) {
            Audit.change(event, sheet, user, "person=" + person,
                    "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date);
        } else {
            Audit.change(event, sheet, user, "person=" + person,
                    "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date, "number=" + number);
        }
    }

    private static long id(String value, String missing) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new NotFoundResponse(missing);
        }
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    private static Map<String, Object> claim(long id, long personId, BigDecimal amount, LocalDate date, String note,
            String status, String number, BigDecimal due, String openedBy, String corrects, LocalDate dueBy) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("personId", personId);
        m.put("amount", amount.setScale(2).toPlainString());
        m.put("date", date.toString());
        m.put("note", note);
        m.put("status", status);
        m.put("number", number);
        m.put("due", due == null ? null : due.setScale(2).toPlainString());
        m.put("openedBy", openedBy);
        m.put("corrects", corrects);
        m.put("dueBy", dueBy.toString());
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
