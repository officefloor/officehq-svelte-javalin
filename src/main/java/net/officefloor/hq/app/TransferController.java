package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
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

/**
 * Transferring a person to another sheet, named by id. A steward only (403); a retired person, or
 * this sheet's own id, is refused (422); another sheet that is archived (423) too — one whose id
 * was never used starts empty, as loading it would. A contact of theirs already on the other sheet
 * (exactly, someone other than the person they merge into) refuses it (409), as does a name or alias
 * of theirs matching two different people there.
 *
 * <p>When their name or an alias is already on the other sheet (as a name or an alias, compared
 * without regard to case), they are merged into that person exactly as a merge does: their claims
 * come after the other's, their name and aliases become the other's aliases, bound figures are lost,
 * and their grades, terms and contact are dropped (a retired person there refuses it, 422). The other
 * sheet then writes PERSON_TRANSFERRED {@code name=<name> from=<sheet>} and PERSON_MERGED
 * {@code from=<name> into=<name>} before its rollup lines.
 *
 * <p>The person arrives on the other sheet with every grade they were given (and its from-date),
 * their terms, contact, aliases and their claims' tags; their claims come with their status, dates,
 * notes, frozen figures, comments and status logs, listed in the order they had. Each claim that had
 * a number receives the next number of the other sheet, in the order the claims were opened (the
 * sheet's today when each was first opened, then the order they were added); a correction or split
 * claim names its claim by the new number. Figures a statement bound are kept, and so are their
 * statements (count and last statement); references and settle batches are not carried.
 *
 * <p>The person leaves this sheet entirely: their patron links (either way), pool memberships,
 * holds, watches, statements and closed-period totals are dropped. This sheet writes
 * PERSON_TRANSFERRED {@code name=<name> to=<sheet>}, the other PERSON_TRANSFERRED
 * {@code name=<name> from=<sheet>}, each followed by that sheet's rollup lines.
 */
public final class TransferController {

    private TransferController() {
    }

    /** A claim of the person being moved. */
    private record Moving(long id, String number, LocalDate openedOn) {
    }

    /** POST /api/sheets/{id}/people/{personId}/transfer {toSheet} — move the person to another sheet. */
    public static void transfer(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String to = toSheet(ctx);
        long newId = Database.transaction(c -> {
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may transfer a person");
            }
            Moved moved = move(c, sheet, user, personId, to);
            Audit.recordAndCommit(c, moved.lines());
            return moved.id();
        });
        ctx.json(Map.of("transferred", personId, "to", to, "personId", newId));
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo — on the sheet a transfer brought the
     * person to, and on the same sheet-today they arrived, a steward transfers them back to the sheet
     * they came from, by exactly the transfer's rules and lines; this sheet then writes
     * PERSON_TRANSFER_UNDONE {@code name=<name> to=<sheet>} and its rollup lines. Anyone else is
     * refused (403); a person who did not arrive by transfer, or on a later day, is refused (422).
     */
    public static void undo(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<String, Object> out = Database.transaction(c -> {
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may undo a transfer");
            }
            PersonController.Person person = PersonController.find(c, sheet, personId);
            String from;
            LocalDate arrivedOn;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT origin_sheet, transferred_on FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    from = rs.getString(1);
                    arrivedOn = rs.getDate(2) == null ? null : rs.getDate(2).toLocalDate();
                }
            }
            if (from == null || arrivedOn == null) {
                throw new HttpResponseException(422, "this person did not arrive by transfer");
            }
            if (!arrivedOn.equals(SheetController.today(c, sheet))) {
                throw new HttpResponseException(422, "a transfer can be undone only on the day it arrived");
            }
            Moved moved = move(c, sheet, user, personId, from);
            List<String> lines = new ArrayList<>(moved.lines());
            lines.addAll(Rollup.withLines(Audit.change("PERSON_TRANSFER_UNDONE", sheet, user,
                    "name=" + person.name(), "to=" + from), c, sheet, user, moved.beforeHere()));
            Audit.recordAndCommit(c, lines);
            return Map.<String, Object>of("undone", personId, "to", from, "personId", moved.id());
        });
        ctx.json(out);
    }

    /** The outcome of moving a person: their id on the other sheet, the audit lines, and this sheet's snapshot before. */
    private record Moved(long id, List<String> lines, Rollup.Snapshot beforeHere) {
    }

    /** Move the person to the other sheet by the transfer's rules, returning the lines to write (not yet written). */
    private static Moved move(Connection c, String sheet, String user, long personId, String to) throws SQLException {
        {
            PersonController.Person person = PersonController.find(c, sheet, personId);
            if (person.retired()) {
                throw new HttpResponseException(422, "a retired person cannot be transferred");
            }
            if (to.equals(sheet)) {
                throw new HttpResponseException(422, "a person cannot be transferred to their own sheet");
            }
            // Lock both sheets, always in the same order, so two transfers cannot wait on each other.
            Rollup.Snapshot beforeHere;
            Rollup.Snapshot beforeThere;
            if (sheet.compareTo(to) < 0) {
                beforeHere = Rollup.before(c, sheet);
                beforeThere = before(c, to, user);
            } else {
                beforeThere = before(c, to, user);
                beforeHere = Rollup.before(c, sheet);
            }
            if (archived(c, to)) {
                throw new HttpResponseException(423, "the other sheet is archived");
            }
            List<String> aliases = aliases(c, personId);
            PersonController.Person match = match(c, to, person, aliases);
            requireContactFree(c, to, person, match);

            if (match != null) {
                if (match.retired()) {
                    throw new HttpResponseException(422, "a retired person cannot be merged");
                }
                copyClaims(c, sheet, to, personId, match.id());
                StatementController.move(c, sheet, personId, to, match.id());
                List<String> names = new ArrayList<>(aliases);
                names.add(person.name());
                for (String alias : names) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                        ps.setString(1, to);
                        ps.setLong(2, match.id());
                        ps.setString(3, alias);
                        ps.executeUpdate();
                    }
                }
                drop(c, personId);
                List<String> lines = new ArrayList<>(Rollup.withLines(Audit.change("PERSON_TRANSFERRED", sheet, user,
                        "name=" + person.name(), "to=" + to), c, sheet, user, beforeHere));
                lines.addAll(Rollup.withLines(List.of(
                        Audit.change("PERSON_TRANSFERRED", to, user, "name=" + person.name(), "from=" + sheet),
                        Audit.change("PERSON_MERGED", to, user, "from=" + person.name(), "into=" + match.name())),
                        c, to, user, beforeThere));
                return new Moved(match.id(), lines, beforeHere);
            }

            long arrived = copyPerson(c, sheet, to, personId);
            copyGrades(c, to, personId, arrived);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_terms (person_id, from_date, terms) "
                            + "SELECT ?, from_date, terms FROM person_terms WHERE person_id = ? ORDER BY from_date")) {
                ps.setLong(1, arrived);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
            for (String alias : aliases) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                    ps.setString(1, to);
                    ps.setLong(2, arrived);
                    ps.setString(3, alias);
                    ps.executeUpdate();
                }
            }
            copyClaims(c, sheet, to, personId, arrived);
            StatementController.move(c, sheet, personId, to, arrived);
            drop(c, personId);

            List<String> lines = new ArrayList<>(Rollup.withLines(Audit.change("PERSON_TRANSFERRED", sheet, user,
                    "name=" + person.name(), "to=" + to), c, sheet, user, beforeHere));
            lines.addAll(Rollup.withLines(Audit.change("PERSON_TRANSFERRED", to, user,
                    "name=" + person.name(), "from=" + sheet), c, to, user, beforeThere));
            return new Moved(arrived, lines, beforeHere);
        }
    }

    /** The other sheet's snapshot, starting it empty (as loading it would) when its id was never used. */
    private static Rollup.Snapshot before(Connection c, String to, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO sheet (id, created_by, today) KEY (id) "
                        + "SELECT ?, ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, to);
            ps.setString(2, user);
            ps.setDate(3, java.sql.Date.valueOf(LocalDate.now()));
            ps.setString(4, to);
            ps.executeUpdate();
        }
        return Rollup.before(c, to);
    }

    private static boolean archived(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private static List<String> aliases(Connection c, long personId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT alias FROM person_alias WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /**
     * The person on the other sheet whose name or an alias is the person's name or an alias (as names
     * are compared); null for none. Matching two different people there refuses it (409).
     */
    private static PersonController.Person match(Connection c, String to, PersonController.Person person,
            List<String> aliases) throws SQLException {
        List<String> names = new ArrayList<>(aliases);
        names.add(0, person.name());
        PersonController.Person match = null;
        for (String name : names) {
            PersonController.Person found = PersonController.findByName(c, to, name);
            if (found == null) {
                continue;
            }
            if (match != null && match.id() != found.id()) {
                throw new ConflictResponse("their names match more than one person on the other sheet");
            }
            match = found;
        }
        return match;
    }

    /** Refuse when the person's contact is already on the other sheet, but for the person they merge into. */
    private static void requireContactFree(Connection c, String to, PersonController.Person person,
            PersonController.Person match) throws SQLException {
        if (person.contact() != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM person WHERE sheet_id = ? AND contact = ? AND id <> ?")) {
                ps.setString(1, to);
                ps.setString(2, person.contact());
                ps.setLong(3, match == null ? -1 : match.id());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("that contact is already in use on the other sheet");
                    }
                }
            }
        }
    }

    /** The person on the other sheet: added there on its today, statements starting at 0, naming this sheet as their origin. */
    private static long copyPerson(Connection c, String sheet, String to, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade, terms, contact, tags, added_on, origin_sheet, transferred_on, list_position) "
                        + "SELECT ?, name, grade, terms, contact, tags, ?, sheet_id, ?, "
                        + "(SELECT COALESCE(MAX(q.list_position), 0) + 1 FROM person q WHERE q.sheet_id = ?) "
                        + "FROM person WHERE id = ? AND sheet_id = ?",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, to);
            Date today = Date.valueOf(SheetController.today(c, to));
            ps.setDate(2, today);
            ps.setDate(3, today); // the day they arrived by transfer
            ps.setString(4, to); // the person goes to the end of the other sheet's list
            ps.setLong(5, personId);
            ps.setString(6, sheet);
            ps.executeUpdate();
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            try (PreparedStatement tags = c.prepareStatement("SELECT tags FROM person WHERE id = ?")) {
                tags.setLong(1, id);
                try (ResultSet rs = tags.executeQuery()) {
                    if (rs.next()) {
                        ClaimController.remember(c, to, rs.getString(1)); // their tags join the other sheet's list
                    }
                }
            }
            return id;
        }
    }

    /** Every grade the person was given, each from its from-date. */
    private static void copyGrades(Connection c, String to, long personId, long arrived) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (person_id, from_date, grade) "
                        + "SELECT ?, from_date, grade FROM person_grade WHERE person_id = ? ORDER BY from_key")) {
            ps.setLong(1, arrived);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, grade FROM person_grade WHERE person_id = ? ORDER BY from_key")) {
            ps.setLong(1, arrived);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    History.grade(c, to, arrived, rs.getDate(1), rs.getString(2));
                }
            }
        }
    }

    private static final String CLAIM_COPIED = "claim_date, note, opened_by, settled_due, amount, status, due_by, "
            + "deferred_until, proofs, proof_photos, late_entry, reminded_on, tags, void_reason, edited_by, stated, stated_due, stated_na, review_on, waived, held, created_on, review_user, pending_on, due_by_set";

    /** The person's claims, in their list order, on the other sheet. */
    private static void copyClaims(Connection c, String sheet, String to, long personId, long arrived)
            throws SQLException {
        List<Moving> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id, k.number, (SELECT MIN(l.on_date) FROM claim_log l WHERE l.claim_id = k.id "
                        + "AND l.status = 'OPEN'), (SELECT MIN(l.on_date) FROM claim_log l WHERE l.claim_id = k.id) "
                        + "FROM claim k WHERE k.sheet_id = ? AND k.person_id = ? ORDER BY k.list_order, k.id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date opened = rs.getDate(3) != null ? rs.getDate(3) : rs.getDate(4);
                    claims.add(new Moving(rs.getLong(1), rs.getString(2), opened == null ? null : opened.toLocalDate()));
                }
            }
        }
        // New numbers, in the order the claims were opened (then the order they were added).
        Map<String, String> numbers = new HashMap<>();
        Map<Long, String> numberOf = new HashMap<>();
        List<Moving> numbered = new ArrayList<>();
        for (Moving m : claims) {
            if (m.number() != null) {
                numbered.add(m);
            }
        }
        numbered.sort(Comparator.comparing(Moving::openedOn, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(Moving::id));
        for (Moving m : numbered) {
            String n = ClaimController.nextNumber(c, to, claimDate(c, m.id()));
            numbers.put(m.number(), n);
            numberOf.put(m.id(), n);
        }
        for (Moving m : claims) {
            long copy;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, number, corrects, split_from, list_order, " + CLAIM_COPIED
                            + ") SELECT ?, ?, ?, ?, ?, NEXT VALUE FOR claim_list_seq, " + CLAIM_COPIED
                            + " FROM claim WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                String[] refs = references(c, m.id());
                ps.setString(1, to);
                ps.setLong(2, arrived);
                ps.setString(3, numberOf.get(m.id()));
                ps.setString(4, refs[0] == null ? null : numbers.get(refs[0]));
                ps.setString(5, refs[1] == null ? null : numbers.get(refs[1]));
                ps.setLong(6, m.id());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    copy = keys.getLong(1);
                }
            }
            for (String sql : List.of(
                    "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) "
                            + "SELECT ?, ?, status, by_user, on_date, due FROM claim_log WHERE claim_id = ? ORDER BY id",
                    "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) "
                            + "SELECT ?, ?, by_user, on_date, text FROM claim_comment WHERE claim_id = ? ORDER BY id",
                    "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) "
                            + "SELECT ?, ?, label, qty, unit FROM claim_line WHERE claim_id = ? ORDER BY id")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, to);
                    ps.setLong(2, copy);
                    ps.setLong(3, m.id());
                    ps.executeUpdate();
                }
            }
            String tags = tags(c, copy);
            ClaimController.remember(c, to, tags);
            History.claim(c, to, copy);
        }
        for (Moving m : claims) {
            for (String sql : List.of(
                    "DELETE FROM claim_log WHERE claim_id = ?",
                    "DELETE FROM claim_comment WHERE claim_id = ?",
                    "DELETE FROM claim_line WHERE claim_id = ?",
                    "DELETE FROM claim_share WHERE claim_id = ?",
                    "DELETE FROM claim_history WHERE claim_id = ?",
                    "DELETE FROM claim WHERE id = ?")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setLong(1, m.id());
                    ps.executeUpdate();
                }
            }
        }
    }

    private static LocalDate claimDate(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT claim_date FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** The numbers the claim names: the claim it corrects and the claim it was split from. */
    private static String[] references(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT corrects, split_from FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new String[] {rs.getString(1), rs.getString(2)};
            }
        }
    }

    private static String tags(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT tags FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Everything else of the person on this sheet is dropped, and then the person. */
    private static void drop(Connection c, long personId) throws SQLException {
        // A crew the person leads stays on the sheet, without a lead.
        try (PreparedStatement ps = c.prepareStatement("UPDATE crew SET lead_id = NULL WHERE lead_id = ?")) {
            ps.setLong(1, personId);
            ps.executeUpdate();
        }
        PlanController.drop(c, personId);
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?")) {
            ps.setLong(1, personId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        for (String sql : List.of(
                "DELETE FROM pool_member WHERE person_id = ?",
                "DELETE FROM crew_member WHERE person_id = ?",
                "DELETE FROM person_alias WHERE person_id = ?",
                "DELETE FROM period_person_total WHERE person_id = ?",
                "DELETE FROM period_person_opening WHERE person_id = ?",
                "DELETE FROM claim_share WHERE person_id = ?",
                "DELETE FROM statement WHERE person_id = ?",
                "DELETE FROM person_hold WHERE person_id = ?",
                "DELETE FROM person_snapshot WHERE person_id = ?",
                "DELETE FROM person_watch WHERE person_id = ?",
                "DELETE FROM person_grade WHERE person_id = ?",
                "DELETE FROM person_terms WHERE person_id = ?",
                "DELETE FROM person_grade_history WHERE person_id = ?",
                "DELETE FROM person_retire_history WHERE person_id = ?",
                "DELETE FROM person_retirement WHERE person_id = ?",
                "DELETE FROM person WHERE id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }
        }
    }

    private static String toSheet(Context ctx) {
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("toSheet");
        String to = raw == null ? "" : raw.toString().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("name the sheet to transfer to");
        }
        return to;
    }

    private static String sheetOf(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "";
            }
        }
    }
}
