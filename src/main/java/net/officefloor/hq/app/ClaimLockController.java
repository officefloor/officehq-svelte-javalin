package net.officefloor.hq.app;

import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Claim locks: opening a claim's editor locks the claim for every other user until the editor is
 * saved or cancelled, or the sheet's today changes.
 */
public final class ClaimLockController {

    private ClaimLockController() {
    }

    /** GET /api/sheets/{id}/claim-locks — the sheet's locks: claim id to the user holding it. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Map<Long, String> out = new LinkedHashMap<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT claim_id, user_name FROM claim_lock WHERE sheet_id = ? ORDER BY claim_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getString(2));
                }
            }
        }
        ctx.json(out);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lock — opens the claim's editor for the user: refused
     * (409) when the claim cannot be edited (not a DRAFT, or in a closed period) or another user
     * holds its lock; nothing is locked then.
     */
    public static void lock(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        Database.transaction(c -> {
            ClaimController.requireEditable(c, sheet, claimId);
            requireNotLockedByOther(c, sheet, claimId, by);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_lock (claim_id, sheet_id, user_name) KEY (claim_id) VALUES (?, ?, ?)")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setString(3, by);
                ps.executeUpdate();
            }
            return null;
        });
        ctx.json(Map.of("claimId", claimId, "lockedBy", by));
    }

    /** POST /api/sheets/{id}/claims/{claimId}/unlock — closes the user's editor: releases their lock. */
    public static void unlock(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        Database.transaction(c -> {
            release(c, sheet, claimId, by);
            return null;
        });
        ctx.json(Map.of("claimId", claimId));
    }

    /** Refused (409) when a user other than {@code by} holds the claim's lock. */
    static void requireNotLockedByOther(Connection c, String sheet, long claimId, String by) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM claim_lock WHERE claim_id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && !rs.getString(1).equals(by)) {
                    throw new ConflictResponse("The claim is being edited by " + rs.getString(1));
                }
            }
        }
    }

    /** Releases the claim's lock when {@code by} holds it. */
    static void release(Connection c, String sheet, long claimId, String by) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_lock WHERE claim_id = ? AND sheet_id = ? AND user_name = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            ps.setString(3, by);
            ps.executeUpdate();
        }
    }

    /** Releases every lock of the sheet (its today changed). */
    static void releaseAll(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM claim_lock WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }
}
