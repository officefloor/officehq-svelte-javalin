package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The audit viewer: shows the sheet's lines of the audit file, as the file holds them. */
public final class AuditController {

    private AuditController() {
    }

    /**
     * GET /api/sheets/{id}/audit?name= — the sheet's audit lines, newest first; with a name, only the
     * lines about that person, followed by those of each of the sheet's descendants (at any depth),
     * sheets by id, each sheet's lines newest first. When that person was transferred here, the lines about them from the
     * sheet they came from follow, newest first, as that sheet's lines are held.
     */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        String name = ctx.queryParam("name");
        List<String> lines = new ArrayList<>(Audit.read(sheet, name));
        boolean named = name != null && !name.isBlank();
        if (named) {
            try (Connection c = Database.dataSource().getConnection()) {
                for (String child : Parents.descendants(c, sheet)) {
                    lines.addAll(Audit.read(child, name));
                }
            }
        }
        String origin = named ? originOf(sheet, name.strip()) : null;
        if (origin != null) {
            lines.addAll(Audit.read(origin, name));
        }
        ctx.json(lines);
    }

    /**
     * GET /api/sheets/{id}/activity — for every user and every event in the sheet's audit lines, one
     * line {@code <user> <EVENT> <count>}, sorted by user then event.
     */
    public static void activity(Context ctx) {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        ctx.json(Audit.activity(sheet));
    }

    /** The sheet the person of this name on the sheet came from; null when they were not transferred in. */
    private static String originOf(String sheet, String name) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT origin FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND origin IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * GET /api/sheets/{id}/claims/{claimId}/timeline — the audit lines about the claim, newest first,
     * as the file holds them: those carrying its number, or for a claim with no number those naming
     * its person, amount and date together.
     */
    public static void claimTimeline(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long claimId;
        try {
            claimId = Long.parseLong(ctx.pathParam("claimId"));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("A claim id is required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.number, cl.amount, cl.claim_date, p.name FROM claim cl"
                                + " JOIN person p ON p.id = cl.person_id AND p.sheet_id = cl.sheet_id"
                                + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("No such claim");
                }
                ctx.json(Audit.readClaim(sheet, rs.getString(1), rs.getString(4),
                        rs.getBigDecimal(2).toPlainString(), rs.getDate(3).toLocalDate().toString()));
            }
        }
    }
}
