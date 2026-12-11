package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A sheet's parent sheet (see {@link SettingsController}): a grade with no rate in force on a date on
 * a sheet takes the parent's rate for that grade and date, then the parent's parent, up to
 * {@link #LEVELS} levels up (see {@link Rollup} and {@code ClaimController.dueNow}).
 */
final class Parents {

    /** How many levels up a sheet's rates are looked for. */
    static final int LEVELS = 3;

    private Parents() {
    }

    /** The sheet's parent; null when none. */
    static String parentOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet this sheet was cloned from; null when it is not a clone. */
    static String sourceOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The sheets whose rates the sheet may take, nearest first: its {@link #ancestors}, then, when it
     * was cloned, the sheet it was cloned from and that sheet's own chain (its ancestors, then its
     * source, and so on). Each sheet appears once; the sheet itself never does.
     */
    static List<String> rateChain(Connection c, String sheet) throws SQLException {
        List<String> chain = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(sheet));
        String at = sheet;
        while (at != null) {
            for (String ancestor : ancestors(c, at)) {
                if (seen.add(ancestor)) {
                    chain.add(ancestor);
                }
            }
            at = sourceOf(c, at);
            if (at == null || !seen.add(at)) {
                break;
            }
            chain.add(at);
        }
        return chain;
    }

    /** Whether a sheet with this id exists (has been loaded). */
    static boolean exists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's ancestors whose rates it may take, nearest first: at most {@link #LEVELS}. */
    static List<String> ancestors(Connection c, String sheet) throws SQLException {
        List<String> up = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(sheet));
        String at = sheet;
        while (up.size() < LEVELS) {
            at = parentOf(c, at);
            if (at == null || !seen.add(at)) {
                break;
            }
            up.add(at);
        }
        return up;
    }

    /** Whether {@code target} is {@code sheet} or one of its ancestors, at any depth. */
    static boolean isSelfOrAncestor(Connection c, String sheet, String target) throws SQLException {
        Set<String> seen = new HashSet<>();
        for (String at = sheet; at != null && seen.add(at); at = parentOf(c, at)) {
            if (at.equals(target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The other sheets of the sheet's tree: all its ancestors, at any depth, and all its descendants,
     * at any depth (among the sheets that exist).
     */
    static List<String> tree(Connection c, String sheet) throws SQLException {
        Set<String> seen = new java.util.LinkedHashSet<>();
        seen.add(sheet);
        for (String at = parentOf(c, sheet); at != null && seen.add(at); at = parentOf(c, at)) {
            // ancestors
        }
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent = ?")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (seen.add(rs.getString(1))) {
                            todo.add(rs.getString(1));
                        }
                    }
                }
            }
        }
        seen.remove(sheet);
        return new ArrayList<>(seen);
    }

    /** The sheet's descendants, at any depth (among the sheets that exist), sorted by id. */
    static List<String> descendants(Connection c, String sheet) throws SQLException {
        Set<String> seen = new java.util.TreeSet<>();
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent = ?")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String id = rs.getString(1);
                        if (!id.equals(sheet) && seen.add(id)) {
                            todo.add(id);
                        }
                    }
                }
            }
        }
        return new ArrayList<>(seen);
    }
}
