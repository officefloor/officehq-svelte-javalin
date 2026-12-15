package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A sheet's descendants: its children (the sheets naming it as their parent, read live), their
 * children, and so on; a repeat is skipped. The consolidated figures add a sheet's own figures (as
 * its screen shows them) to its descendants' figures, each as that sheet shows it now
 * ({@link Rollup#snapshot}); while the screen is shown as of a date ({@link AsOfView}), each as it
 * stood at the end of that date, with that date as its today ({@link SheetHistory#view}).
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    record Figures(int people, String dueTotal, String overdueTotal) {
    }

    /**
     * The descendants' figures added up, and the sheet's own figures as it stands; and, for the trim
     * over the whole tree and the people counted once across it, each descendant person's due-total
     * (n/a left out), each one's overdue-total, and each one's name and aliases in the comparison
     * form (as names are compared); and each one's settled-total, open-total and cut total.
     */
    record Consolidated(int people, String dueTotal, String overdueTotal, Figures own,
            Map<String, String> gradeDueTotals, Map<String, Integer> statusCounts,
            List<String> personDues, List<String> personOverdues, List<List<String>> personNames,
            int overdueCount, List<String> personSettleds, List<String> personOpens, List<String> personCuts) {
    }

    /** A sheet's figures, with each person's name and aliases in the comparison form. */
    private record SheetFigures(Rollup.Snapshot snapshot, Map<Long, List<String>> names) {
    }

    static final List<String> STATUSES = List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /**
     * GET /api/sheets/{id}/descendants/figures -> {people, dueTotal, overdueTotal, gradeDueTotals,
     * statusCounts}: the descendants'
     * figures added up (0 with none), each sheet as it stands, or, while the screen is shown as of a
     * date, as it stood at the end of that date; and {own}: the sheet's own figures the same way.
     */
    public static void figures(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        int people = 0;
        BigDecimal due = BigDecimal.ZERO;
        BigDecimal overdue = BigDecimal.ZERO;
        Figures own = new Figures(0, "0.00", "0.00");
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        Map<String, Integer> statuses = new LinkedHashMap<>();
        STATUSES.forEach(st -> statuses.put(st, 0));
        List<String> personDues = new ArrayList<>();
        List<String> personOverdues = new ArrayList<>();
        List<List<String>> personNames = new ArrayList<>();
        int overdueCount = 0;
        List<String> personSettleds = new ArrayList<>();
        List<String> personOpens = new ArrayList<>();
        List<String> personCuts = new ArrayList<>();
        LocalDate asOf = AsOfView.date(ctx);
        LocalDate preview = asOf == null ? AsOfView.preview(ctx) : null;
        try (Connection c = Database.live().getConnection()) {
            // per grade: the sheet's own grades, then any other grade a descendant has
            GradeController.gradesOf(c, sheet).forEach(g -> gradeDue.put(g, BigDecimal.ZERO));
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM PUBLIC.sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        Rollup.Snapshot s = snapshot(c, sheet, asOf, preview).snapshot();
                        own = new Figures(s.people().size(), s.dueTotal(), s.overdueTotal());
                    }
                }
            }
            for (String d : descendants(c, sheet)) {
                GradeController.gradesOf(c, d).forEach(g -> gradeDue.putIfAbsent(g, BigDecimal.ZERO));
                SheetFigures sf = snapshot(c, d, asOf, preview);
                Rollup.Snapshot s = sf.snapshot();
                people += s.people().size();
                s.people().forEach((id, p) -> {
                    if (!"n/a".equals(p.dueTotal())) {
                        personDues.add(p.dueTotal());
                    }
                    personOverdues.add(p.overdueTotal());
                    personSettleds.add(p.settledTotal());
                    personOpens.add(p.openTotal());
                    personCuts.add(p.cutTotal());
                    personNames.add(sf.names().getOrDefault(id, List.of()));
                });
                due = due.add(new BigDecimal(s.dueTotal()));
                overdue = overdue.add(new BigDecimal(s.overdueTotal()));
                // per grade: the due-totals of the people not retired on it (n/a skipped)
                for (Rollup.Figures p : s.people().values()) {
                    if (!p.retired() && p.grade() != null && !"n/a".equals(p.dueTotal())) {
                        gradeDue.merge(p.grade(), new BigDecimal(p.dueTotal()), BigDecimal::add);
                    }
                }
                s.statusCounts().forEach((st, n) -> statuses.merge(st, n, Integer::sum));
                overdueCount += s.overdueCount();
            }
        }
        Map<String, String> gradeDueTotals = new LinkedHashMap<>();
        gradeDue.forEach((g, v) -> gradeDueTotals.put(g, v.setScale(2).toPlainString()));
        ctx.json(new Consolidated(people, due.setScale(2).toPlainString(), overdue.setScale(2).toPlainString(), own,
                gradeDueTotals, statuses, personDues, personOverdues, personNames, overdueCount,
                personSettleds, personOpens, personCuts));
    }

    /** A person of the tree as the tree export lists them: their sheet, name, grade in force (blank with none) and due-total. */
    record TreePerson(String sheet, String name, String grade, String dueTotal) {
    }

    /**
     * GET /api/sheets/{id}/tree/people -> [{sheet, name, grade, dueTotal}]: the people of the whole
     * tree the sheet is in (its topmost ancestor and all that one's descendants): the sheet's own
     * first in list order, then the other sheets' by sheet id, each in list order; each sheet as it
     * stands, or, while the screen is shown as of a date, as it stood at the end of that date.
     */
    public static void treePeople(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        LocalDate asOf = AsOfView.date(ctx);
        LocalDate preview = asOf == null ? AsOfView.preview(ctx) : null;
        List<TreePerson> out = new ArrayList<>();
        try (Connection c = Database.live().getConnection()) {
            String root = sheet;
            Set<String> seen = new HashSet<>(List.of(sheet));
            for (String p = RateController.parentOf(c, sheet); p != null && !p.isBlank() && seen.add(p);
                    p = RateController.parentOf(c, p)) {
                root = p;
            }
            List<String> others = new ArrayList<>(descendants(c, root));
            if (!root.equals(sheet)) {
                others.add(root);
            }
            others.remove(sheet);
            others.sort(null);
            List<String> sheets = new ArrayList<>(List.of(sheet));
            sheets.addAll(others);
            for (String s : sheets) {
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM PUBLIC.sheet WHERE id = ?")) {
                    ps.setString(1, s);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            continue;
                        }
                    }
                }
                for (Rollup.Figures p : snapshot(c, s, asOf, preview).snapshot().people().values()) {
                    out.add(new TreePerson(s, p.name(), p.grade() == null ? "" : p.grade(), p.dueTotal()));
                }
            }
        }
        ctx.json(out);
    }

    /**
     * GET /api/sheets/{id}/grade-due-totals -> {exists, gradeDueTotals}: per grade, the due-totals of
     * the sheet's people not retired on it added up (n/a skipped), as its summary shows them; while the
     * screen is shown as of a date, as it stood at the end of that date. A sheet that does not exist
     * gives exists=false and no grades.
     */
    record GradeDueTotals(boolean exists, Map<String, String> gradeDueTotals) {
    }

    public static void gradeDueTotals(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        LocalDate asOf = AsOfView.date(ctx);
        LocalDate preview = asOf == null ? AsOfView.preview(ctx) : null;
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        try (Connection c = Database.live().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM PUBLIC.sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        ctx.json(new GradeDueTotals(false, Map.of()));
                        return;
                    }
                }
            }
            for (Rollup.Figures p : snapshot(c, sheet, asOf, preview).snapshot().people().values()) {
                if (!p.retired() && p.grade() != null && !"n/a".equals(p.dueTotal())) {
                    gradeDue.merge(p.grade(), new BigDecimal(p.dueTotal()), BigDecimal::add);
                }
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        gradeDue.forEach((g, v) -> out.put(g, v.setScale(2).toPlainString()));
        ctx.json(new GradeDueTotals(true, out));
    }

    /**
     * A sheet's figures as it stands (asOf null), or as it stood at the end of asOf with that date as
     * its today, worked out by the same code on a view of it ({@link SheetHistory#view}).
     */
    private static SheetFigures snapshot(Connection c, String sheet, LocalDate asOf, LocalDate preview)
            throws SQLException {
        if (asOf == null && preview == null) {
            return new SheetFigures(Rollup.snapshot(c, sheet), names(c, sheet));
        }
        String schema;
        synchronized (Audit.class) { // one schema change at a time: H2 locks its catalogue for each
            schema = asOf != null ? SheetHistory.view(c, sheet, asOf) : SheetHistory.preview(c, sheet, preview);
        }
        if (schema == null) {
            return new SheetFigures(Rollup.snapshot(c, sheet), names(c, sheet));
        }
        try (Statement st = c.createStatement()) {
            st.execute("SET SCHEMA " + schema);
            AsOfView.setAsOf(asOf); // ancestors' rates as of the date too
            try {
                return new SheetFigures(Rollup.snapshot(c, sheet), names(c, sheet));
            } finally {
                AsOfView.setAsOf(null);
                st.execute("SET SCHEMA PUBLIC");
                synchronized (Audit.class) {
                    SheetHistory.drop(c, schema);
                }
            }
        }
    }

    /** Each person of the sheet (in the current schema): their name and aliases, as names are compared. */
    private static Map<Long, List<String>> names(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, LOWER(name) FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, LOWER(alias) FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }

    /** The sheet's descendants, breadth first, the sheet itself and repeats left out. */
    static List<String> descendants(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        seen.add(sheet);
        Deque<String> queue = new ArrayDeque<>(List.of(sheet));
        while (!queue.isEmpty()) {
            for (String child : children(c, queue.poll())) {
                if (seen.add(child)) {
                    out.add(child);
                    queue.add(child);
                }
            }
        }
        return out;
    }

    private static List<String> children(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.sheet_id FROM PUBLIC.sheet_setting s JOIN PUBLIC.sheet sh ON sh.id = s.sheet_id"
                        + " WHERE s.setting_key = ? AND s.setting_value = ? ORDER BY s.sheet_id")) {
            ps.setString(1, SettingController.PARENT);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }
}
