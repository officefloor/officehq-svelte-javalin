package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A steward's flag on a person: a reason and an until date. While the sheet's today is on or
 * before the until date the flag is in force: only a steward may open a claim of the person.
 * After the date the flag has no effect.
 */
public final class PersonFlags {

    private PersonFlags() {
    }

    /** The flag form: the reason and the until date (YYYY-MM-DD). */
    public record FlagForm(String reason, String until) {
    }

    /** A person's flag. */
    public record Flag(String reason, String until) {
    }

    /** The flags of the sheet's people, by person id (the screen shows those in force on its today). */
    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(flagsOf(c, sheet));
        }
    }

    /**
     * Flag the person: refused (403) for anyone but a steward, (400) for a blank reason or an until
     * date not YYYY-MM-DD. A new flag replaces the person's earlier one. Answers with the sheet's flags.
     */
    public static void flag(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        FlagForm form = ctx.bodyAsClass(FlagForm.class);
        String reason = form == null || form.reason() == null ? "" : form.reason().trim();
        String untilText = form == null || form.until() == null ? "" : form.until().trim();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            String name = nameOf(c, sheet, id);
            if (name == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can flag a person");
            }
            if (reason.isEmpty()) {
                throw new BadRequestResponse("A flag needs a reason");
            }
            LocalDate until;
            try {
                until = LocalDate.parse(untilText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A flag's until date is YYYY-MM-DD");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET flag_reason = ?, flag_until = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, reason);
                ps.setDate(2, Date.valueOf(until));
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERSON_FLAGGED", sheet, user, "name=" + name, "reason=" + reason, "until=" + until);
            ctx.json(flagsOf(c, sheet));
        });
    }

    /** Refuse (403) opening a claim of a person whose flag is in force, unless the user is a steward. */
    static void refuseIfFlagged(Connection c, String sheet, String user, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT flag_until FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getDate(1) == null) {
                    return;
                }
                LocalDate until = rs.getDate(1).toLocalDate();
                if (SheetController.today(c, sheet).isAfter(until)) {
                    return;
                }
            }
        }
        if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
            throw new ForbiddenResponse("Only a steward can open a claim of a flagged person");
        }
    }

    private static Map<Long, Flag> flagsOf(Connection c, String sheet) throws SQLException {
        Map<Long, Flag> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, flag_reason, flag_until FROM person WHERE sheet_id = ? AND flag_until IS NOT NULL ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), new Flag(rs.getString(2), rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    private static String nameOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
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
