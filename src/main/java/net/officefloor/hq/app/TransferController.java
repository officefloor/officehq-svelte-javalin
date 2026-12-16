package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Transferring a person to another sheet by id. The person arrives on the other sheet with every
 * grade they were given (and its from-date), their terms, contact and aliases, and their claims
 * (status, dates, notes, tags, frozen settled figures and status logs). Each claim that had a
 * number takes the other sheet's next number, in the order the claims were opened (the sheet's
 * today when each was first opened, then the order they were added). Figures a statement bound are
 * kept, and the person arrives with their statement count and statements (merged into someone, that
 * person's count becomes their own plus the arriving one's, and their last statement stays theirs, or,
 * having none, becomes the arriving one's); references are not carried. The person then leaves this
 * sheet entirely: patron links, pool memberships, watches, holds, statements and claim comments go.
 * Arriving where a person already has their name or an alias, they are merged into that person.
 */
public final class TransferController {

    private TransferController() {
    }

    /** Body of a transfer: the id of the sheet the person goes to. */
    public record TransferRequest(String toSheet) {
    }

    /** One claim as it is carried: its source row's values. */
    private record Carried(long id, long listed, java.math.BigDecimal amount, Date date, String note, String status,
            String number, java.math.BigDecimal settledDue, String openedBy, String corrects, Date dueBy,
            Date deferredUntil, int proofs, String splitFrom, boolean lateEntry, Date remindedOn, String tags,
            String voidReason, String editedBy, Integer terms, LocalDate openedOn, boolean stated,
            java.math.BigDecimal statedDue, boolean waived, int photos, boolean held) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer with body {"toSheet"}: a steward transfers
     * the person to the other sheet. When a person there has the same name or alias (as names are
     * compared) the arriving person is merged into them, as a merge does: their claims follow the
     * other's, their name and aliases become aliases of the other, bound figures are kept and their
     * grades, terms and contact are dropped. Refused (403) for anyone but a steward, (409) for a
     * retired person (either one, when merging), this sheet's own id, names matching more than one
     * person there, a contact already on the other sheet (when not merging), or a name or alias
     * another sheet of its tree uses; 404 when the person does not exist. An id never used starts an
     * empty sheet. Returns this sheet's people and pools.
     */
    public static void transfer(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        TransferRequest req = ctx.bodyAsClass(TransferRequest.class);
        if (req == null || req.toSheet() == null || req.toSheet().isBlank()) {
            throw new BadRequestResponse("type the id of the sheet to transfer to");
        }
        String to = req.toSheet().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
                Moved m = move(c, sheet, user, personId, to);
                Audit.commitTwo(c, user,
                        sheet, before, Audit.line("PERSON_TRANSFERRED", sheet, user, "name", m.name(), "to", to),
                        to, m.toBefore(), m.toEntries());
                ctx.json(new PersonController.Merged(PersonController.list(c, sheet), PoolController.bySheet(c, sheet), CrewController.bySheet(c, sheet)));
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo: on the sheet a transfer brought the
     * person to, a steward undoes it on the same sheet-today they arrived. The person is transferred
     * back to the sheet they came from by exactly the transfer's rules and lines, and this sheet then
     * writes PERSON_TRANSFER_UNDONE name=&lt;name&gt; to=&lt;sheet id&gt;. Refused (403) for anyone
     * but a steward, (409) for a person who did not arrive here by transfer or on a later day, and as
     * the transfer refuses; 404 when the person does not exist. Returns this sheet's people and pools.
     */
    public static void undo(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
                if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can undo a transfer");
                }
                String origin;
                Date arrived;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT origin_sheet, arrived_on FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such person");
                        }
                        origin = rs.getString(1);
                        arrived = rs.getDate(2);
                    }
                }
                if (origin == null || arrived == null) {
                    throw new ConflictResponse("this person did not arrive by transfer");
                }
                if (!arrived.toLocalDate().equals(SheetController.today(c, sheet))) {
                    throw new ConflictResponse("a transfer can only be undone on the day the person arrived");
                }
                Moved m = move(c, sheet, user, personId, origin);
                Rollup.Snapshot after = Rollup.take(c, sheet);
                Rollup.Snapshot toAfter = Rollup.take(c, origin);
                List<String> lines = new ArrayList<>();
                lines.add(Audit.line("PERSON_TRANSFERRED", sheet, user, "name", m.name(), "to", origin));
                lines.addAll(Rollup.lines(sheet, user, before, after));
                lines.addAll(m.toEntries());
                lines.addAll(Rollup.lines(origin, user, m.toBefore(), toAfter));
                lines.add(Audit.line("PERSON_TRANSFER_UNDONE", sheet, user, "name", m.name(), "to", origin));
                lines.addAll(Rollup.lines(sheet, user, before, after));
                Audit.commit(c, lines);
                ctx.json(new PersonController.Merged(PersonController.list(c, sheet), PoolController.bySheet(c, sheet), CrewController.bySheet(c, sheet)));
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** What a move wrote: the person's name, the other sheet's figures before it, and its lines there. */
    private record Moved(String name, Rollup.Snapshot toBefore, List<String> toEntries) {
    }

    /**
     * Moves the person to the other sheet by the transfer's rules, writing nothing to the audit file;
     * the caller commits and writes the lines.
     */
    private static Moved move(Connection c, String sheet, String user, long personId, String to) throws SQLException {
        if (!"steward".equals(SettingsController.role(c, sheet, user))) {
            throw new ForbiddenResponse("only a steward can transfer people");
        }
        if (to.equals(sheet)) {
            throw new ConflictResponse("a person cannot be transferred to their own sheet");
        }
        // An id never used starts an empty sheet, as loading it would.
        SheetController.start(c, to, user);
        if (SheetController.archived(c, to)) {
            throw new ConflictResponse("the other sheet is archived");
        }
        String name;
        Integer terms;
        String contact;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, retired_from, terms, contact FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person");
                }
                if (rs.getDate(2) != null) {
                    throw new ConflictResponse("a retired person cannot be transferred");
                }
                name = rs.getString(1);
                terms = (Integer) rs.getObject(3);
                contact = rs.getString(4);
            }
        }
        List<String> aliases = PersonController.aliasesBySheet(c, sheet).getOrDefault(personId, List.of());
        List<PersonController.DatedGrade> grades =
                PersonController.gradesBySheet(c, sheet).getOrDefault(personId, List.of());
        List<PersonController.DatedTerms> datedTerms = PersonController.datedTerms(c, sheet, personId);

        // A person on the other sheet with the same name or alias takes the arriving person in,
        // as a merge does; a name or alias another sheet of the other sheet's tree uses refuses
        // the transfer (this sheet aside: they leave it).
        List<String> names = new ArrayList<>();
        names.add(name);
        names.addAll(aliases);
        Set<String> tree = PersonController.treeKeys(c, to, sheet);
        for (String n : names) {
            if (tree.contains(PersonController.nameKey(n))) {
                throw new ConflictResponse("that name is already in use on a sheet of that tree");
            }
        }
        Long intoId = matching(c, to, names);
        String into = null;
        if (intoId == null) {
            PersonController.requireContactFree(c, to, contact, null);
        } else {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, intoId);
                ps.setString(2, to);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getDate(2) != null) {
                        throw new ConflictResponse("a retired person cannot be merged");
                    }
                    into = rs.getString(1);
                }
            }
        }

        Rollup.Snapshot toBefore = Rollup.take(c, to);
        List<Carried> claims = claims(c, sheet, personId);

        // The person on the other sheet: the one merged into, or a new one.
        long newId;
        if (intoId != null) {
            newId = intoId;
            // Name and aliases: aliases of the one merged into; grades, terms and contact dropped.
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                for (String alias : names) {
                    ps.setString(1, to);
                    ps.setLong(2, newId);
                    ps.setString(3, alias);
                    ps.executeUpdate();
                }
            }
        } else {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms, contact, origin_sheet, arrived_on, position) VALUES (?, ?, ?, ?, ?, ?, "
                        + "(SELECT COALESCE(MAX(position), 0) + 1 FROM person WHERE sheet_id = ?))",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, to);
            ps.setString(2, name);
            ps.setObject(3, terms, java.sql.Types.INTEGER);
            ps.setString(4, contact);
            ps.setString(5, sheet);
            ps.setDate(6, Date.valueOf(SheetController.today(c, to)));
            ps.setString(7, to);
            PersonController.executeUnique(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        for (PersonController.DatedGrade g : grades) {
            PersonController.recordGrade(c, to, newId, g.grade(),
                    g.from() == null ? null : LocalDate.parse(g.from()));
        }
        for (PersonController.DatedTerms t : datedTerms) {
            PersonController.recordDatedTerms(c, to, newId, t.terms(), LocalDate.parse(t.from()));
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
            for (String alias : aliases) {
                ps.setString(1, to);
                ps.setLong(2, newId);
                ps.setString(3, alias);
                ps.executeUpdate();
            }
        }
        }

        // Numbers: the other sheet's next, in the order the claims were opened.
        List<Carried> numbered = new ArrayList<>();
        for (Carried cl : claims) {
            if (cl.number() != null) {
                numbered.add(cl);
            }
        }
        numbered.sort(Comparator.comparing(Carried::openedOn).thenComparingLong(Carried::id));
        Map<String, String> renumbered = new HashMap<>();
        Map<Long, String> numberOf = new HashMap<>();
        for (Carried cl : numbered) {
            String n = ClaimController.nextNumber(c, to, cl.date().toLocalDate());
            renumbered.put(cl.number(), n);
            numberOf.put(cl.id(), n);
        }

        // Claims, in their list order, so they keep it; then their logs.
        try (PreparedStatement ins = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, claim_number, settled_due, "
                        + "opened_by, corrects, due_by, deferred_until, proofs, split_from, late_entry, reminded_on, tags, "
                        + "void_reason, edited_by, terms, stated, stated_due, waived, photo_proofs, held) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS);
                PreparedStatement log = c.prepareStatement(
                        "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) "
                                + "SELECT ?, ?, status, by_user, log_date, due FROM claim_log "
                                + "WHERE sheet_id = ? AND claim_id = ? ORDER BY id")) {
            for (Carried cl : claims) {
                ins.setString(1, to);
                ins.setLong(2, newId);
                ins.setBigDecimal(3, cl.amount());
                ins.setDate(4, cl.date());
                ins.setString(5, cl.note());
                ins.setString(6, cl.status());
                ins.setString(7, numberOf.get(cl.id()));
                ins.setBigDecimal(8, cl.settledDue());
                ins.setString(9, cl.openedBy());
                ins.setString(10, cl.corrects() == null ? null : renumbered.get(cl.corrects()));
                ins.setDate(11, cl.dueBy());
                ins.setDate(12, cl.deferredUntil());
                ins.setInt(13, cl.proofs());
                ins.setString(14, cl.splitFrom() == null ? null : renumbered.get(cl.splitFrom()));
                ins.setBoolean(15, cl.lateEntry());
                ins.setDate(16, cl.remindedOn());
                ins.setString(17, cl.tags());
                ins.setString(18, cl.voidReason());
                ins.setString(19, cl.editedBy());
                ins.setObject(20, cl.terms(), java.sql.Types.INTEGER);
                ins.setBoolean(21, cl.stated());
                ins.setBigDecimal(22, cl.statedDue());
                ins.setBoolean(23, cl.waived());
                ins.setInt(24, cl.photos());
                ins.setBoolean(25, cl.held());
                ins.executeUpdate();
                long newClaim;
                try (ResultSet keys = ins.getGeneratedKeys()) {
                    keys.next();
                    newClaim = keys.getLong(1);
                }
                log.setString(1, to);
                log.setLong(2, newClaim);
                log.setString(3, sheet);
                log.setLong(4, cl.id());
                log.executeUpdate();
                ClaimController.recordTags(c, to, cl.tags());
            }
        }

        // Statements: counted and kept by the person on the other sheet.
        PersonController.takeStatements(c, sheet, personId, to, newId);

        // The person leaves this sheet entirely.
        execute(c, "DELETE FROM claim_log WHERE sheet_id = ? AND claim_id IN "
                + "(SELECT id FROM claim WHERE sheet_id = ? AND person_id = ?)", sheet, sheet, personId);
        execute(c, "DELETE FROM claim_comment WHERE sheet_id = ? AND claim_id IN "
                + "(SELECT id FROM claim WHERE sheet_id = ? AND person_id = ?)", sheet, sheet, personId);
        execute(c, "DELETE FROM claim_line WHERE sheet_id = ? AND claim_id IN "
                + "(SELECT id FROM claim WHERE sheet_id = ? AND person_id = ?)", sheet, sheet, personId);
        execute(c, "DELETE FROM claim WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_patron WHERE sheet_id = ? AND (person_id = ? OR patron_id = ?)",
                sheet, personId, personId);
        execute(c, "DELETE FROM pool_member WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM crew_member WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        // The crews the person leads stay, without a lead.
        execute(c, "UPDATE crew SET lead_id = NULL WHERE sheet_id = ? AND lead_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_hold WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_retirement WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_snapshot WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_alias WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_terms WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM person_opening WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        execute(c, "DELETE FROM statement WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE person_id = ?")) {
            ps.setLong(1, personId);
            ps.executeUpdate();
        }
        execute(c, "DELETE FROM person WHERE sheet_id = ? AND id = ?", sheet, personId);

        List<String> toEntries = new ArrayList<>();
        toEntries.add(Audit.line("PERSON_TRANSFERRED", to, user, "name", name, "from", sheet));
        if (into != null) {
            toEntries.add(Audit.line("PERSON_MERGED", to, user, "from", name, "into", into));
        }
        return new Moved(name, toBefore, toEntries);
    }

    /**
     * The person on the sheet whose name or an alias equals, as names are compared, one of
     * {@code names}; null when there is none. Refused (409) when they match more than one person.
     */
    private static Long matching(Connection c, String sheet, List<String> names) throws SQLException {
        Set<String> keys = new java.util.HashSet<>();
        for (String n : names) {
            keys.add(PersonController.nameKey(n));
        }
        Set<Long> found = new java.util.LinkedHashSet<>();
        for (String sql : List.of("SELECT id, name FROM person WHERE sheet_id = ?",
                "SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (keys.contains(PersonController.nameKey(rs.getString(2)))) {
                            found.add(rs.getLong(1));
                        }
                    }
                }
            }
        }
        if (found.size() > 1) {
            throw new ConflictResponse("those names belong to more than one person on that sheet");
        }
        return found.isEmpty() ? null : found.iterator().next();
    }

    /** The person's claims in their list order (oldest listed first), with the day each was first opened. */
    private static List<Carried> claims(Connection c, String sheet, long personId) throws SQLException {
        List<Carried> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.listed, cl.amount, cl.claim_date, cl.note, cl.status, cl.claim_number, cl.settled_due, "
                        + "cl.opened_by, cl.corrects, cl.due_by, cl.deferred_until, cl.proofs, cl.split_from, cl.late_entry, "
                        + "cl.reminded_on, cl.tags, cl.void_reason, cl.edited_by, cl.terms, cl.stated, cl.stated_due, "
                        + "(SELECT l.log_date FROM claim_log l WHERE l.sheet_id = cl.sheet_id AND l.claim_id = cl.id "
                        + "AND l.status = 'OPEN' ORDER BY l.id LIMIT 1), cl.waived, cl.photo_proofs, cl.held "
                        + "FROM claim cl WHERE cl.sheet_id = ? AND cl.person_id = ? ORDER BY cl.listed, cl.id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date opened = rs.getDate(23);
                    out.add(new Carried(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3), rs.getDate(4),
                            rs.getString(5), rs.getString(6), rs.getString(7), rs.getBigDecimal(8), rs.getString(9),
                            rs.getString(10), rs.getDate(11), rs.getDate(12), rs.getInt(13), rs.getString(14),
                            rs.getBoolean(15), rs.getDate(16), rs.getString(17), rs.getString(18), rs.getString(19),
                            (Integer) rs.getObject(20),
                            opened != null ? opened.toLocalDate() : rs.getDate(4).toLocalDate(),
                            rs.getBoolean(21), rs.getBigDecimal(22), rs.getBoolean(24), rs.getInt(25), rs.getBoolean(26)));
                }
            }
        }
        return out;
    }

    private static void execute(Connection c, String sql, String sheet, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 2, args[i]);
            }
            ps.executeUpdate();
        }
    }
}
