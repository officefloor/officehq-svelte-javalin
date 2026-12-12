package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * A steward's flag on a person: a reason and an until-date. While the sheet's today is on or before
 * the until-date the flag is in force: the person's row shows the reason, and only a steward may open
 * a claim of theirs (alone, by the bulk open or by a paste). After it the flag has no effect.
 */
public final class FlagController {

    private FlagController() {
    }

    /** The body of a flag: its reason and its until-date (yyyy-mm-dd). */
    public record FlagInput(String reason, String until) {
    }

    /** A person's flag: the person's id, the reason and the until-date. */
    public record Flag(long personId, String reason, String until) {
    }

    /** GET /api/sheets/{id}/flags — every flag on the sheet, in force or not. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(flags(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag — a steward flags the person with a reason until a
     * date (PERSON_FLAGGED), replacing any flag the person had. Refused (409) for anyone but a steward
     * or on an archived sheet, (400) for a blank reason or an until-date not yyyy-mm-dd. Replies with
     * the sheet's flags.
     */
    public static void flag(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        FlagInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(FlagInput.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        String untilText = body == null || body.until() == null ? "" : body.until().trim();
        List<Flag> saved = Database.transaction(c -> {
            if (SheetController.archived(c, sheet)) {
                throw new ConflictResponse("An archived sheet cannot be changed");
            }
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can flag a person");
            }
            PersonController.Person person = PersonController.person(c, sheet, personId);
            if (reason.isEmpty()) {
                throw new BadRequestResponse("A flag needs a reason");
            }
            LocalDate until;
            try {
                until = LocalDate.parse(untilText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The until-date must be yyyy-mm-dd");
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM person_flag WHERE person_id = ?")) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_flag (sheet_id, person_id, reason, until_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, reason);
                ps.setDate(4, Date.valueOf(until));
                ps.executeUpdate();
            }
            Audit.change("PERSON_FLAGGED", sheet, by, "name=" + person.name(), "reason=" + reason,
                    "until=" + until);
            return flags(c, sheet);
        });
        ctx.json(saved);
    }

    /** Every flag on the sheet, in the order made. */
    static List<Flag> flags(Connection c, String sheet) throws SQLException {
        List<Flag> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, reason, until_date FROM person_flag WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Flag(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** Whether the person has a flag in force on the sheet's today. */
    static boolean flagged(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_flag WHERE sheet_id = ? AND person_id = ? AND until_date >= ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(SheetController.today(c, sheet)));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
