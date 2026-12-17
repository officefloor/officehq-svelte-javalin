package net.officefloor.hq.app;

import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The sheet's rollup: each person's claimed and due-total, and the sheet's claimed-total and
 * due-total, figured exactly as the screen shows them.
 *
 * <ul>
 * <li>A person's claimed is the sum of the amounts of their counting (OPEN or SETTLED) claims.</li>
 * <li>A person's due-total is the sum of their counting claims' figures (a settled claim's frozen
 * due, otherwise the figure their last statement bound it to, otherwise its amount at the rate of
 * the person's grade in force on the claim's date; none counts as 0.00). It is n/a when the grade
 * has no rate in force on the sheet's today and no counting claim keeps a frozen or bound figure.</li>
 * <li>The sheet's totals are the sums over everyone (n/a counting as 0.00).</li>
 * </ul>
 *
 * <p>A change takes a {@link #before} snapshot first (which locks the sheet, so changes to one sheet
 * happen one at a time), makes its change, and then appends {@link #lines} to its own audit record:
 * a ROLLUP line per person whose figures moved (or who is new), in the order they were added, then a
 * TOTALS line when the sheet's totals moved.
 */
public final class Rollup {

    private Rollup() {
    }

    record Figures(String name, String claimed, String dueTotal) {
    }

    record Snapshot(Map<Long, Figures> people, String claimedTotal, String dueTotal) {
    }

    /** Lock the sheet for this change and take its rollup as it stands before the change. */
    static Snapshot before(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
            }
        }
        return snapshot(c, sheet);
    }

    /** The ROLLUP and TOTALS lines for what moved between {@code before} and the sheet now. */
    static List<String> lines(Connection c, String sheet, String user, Snapshot before) throws SQLException {
        Snapshot after = snapshot(c, sheet);
        List<String> lines = new ArrayList<>();
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was == null || !was.claimed().equals(now.claimed()) || !was.dueTotal().equals(now.dueTotal())) {
                lines.add(Audit.change("ROLLUP", sheet, user,
                        "person=" + now.name(), "claimed=" + now.claimed(), "due-total=" + now.dueTotal()));
            }
        }
        if (!Objects.equals(before.claimedTotal(), after.claimedTotal())
                || !Objects.equals(before.dueTotal(), after.dueTotal())) {
            lines.add(Audit.change("TOTALS", sheet, user,
                    "claimed-total=" + after.claimedTotal(), "due-total=" + after.dueTotal()));
        }
        return lines;
    }

    /** The change's own line followed by its rollup lines. */
    static List<String> withLines(String entry, Connection c, String sheet, String user, Snapshot before)
            throws SQLException {
        List<String> all = new ArrayList<>();
        all.add(entry);
        all.addAll(lines(c, sheet, user, before));
        return all;
    }

    private record Rate(LocalDate from, BigDecimal pct) { // from: null applies from the start
    }

    private static LocalDate key(Rate r) {
        return r.from() == null ? LocalDate.MIN : r.from();
    }

    private static BigDecimal rateOn(List<Rate> rates, LocalDate date) {
        Rate best = null;
        for (Rate r : rates) {
            if (r.from() != null && r.from().isAfter(date)) {
                continue;
            }
            if (best == null || key(r).isAfter(key(best))) {
                best = r;
            }
        }
        return best == null ? null : best.pct();
    }

    private static Snapshot snapshot(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<String, List<Rate>> rates = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, from_date, pct FROM rate WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(2);
                    rates.computeIfAbsent(rs.getString(1), g -> new ArrayList<>())
                            .add(new Rate(from == null ? null : from.toLocalDate(), rs.getBigDecimal(3)));
                }
            }
        }
        final class Acc {
            String name;
            String grade;
            BigDecimal claimed = BigDecimal.ZERO.setScale(2);
            BigDecimal due = BigDecimal.ZERO.setScale(2);
            boolean kept;
        }
        Map<Long, Acc> people = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Acc a = new Acc();
                    a.name = rs.getString(2);
                    a.grade = rs.getString(3);
                    people.put(rs.getLong(1), a);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, amount, claim_date, settled_due, stated, stated_due FROM claim "
                        + "WHERE sheet_id = ? AND status IN ('OPEN', 'SETTLED')")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Acc a = people.get(rs.getLong(1));
                    if (a == null) {
                        continue;
                    }
                    BigDecimal amount = rs.getBigDecimal(2);
                    BigDecimal settled = rs.getBigDecimal(4);
                    BigDecimal bound = rs.getBoolean(5) ? rs.getBigDecimal(6) : null;
                    a.claimed = a.claimed.add(amount);
                    BigDecimal figure;
                    if (settled != null) {
                        figure = settled;
                    } else if (bound != null) {
                        figure = bound;
                    } else {
                        figure = ClaimController.due(amount,
                                rateOn(rates.getOrDefault(a.grade, List.of()), rs.getDate(3).toLocalDate()));
                    }
                    if (settled != null || bound != null) {
                        a.kept = true;
                    }
                    if (figure != null) {
                        a.due = a.due.add(figure);
                    }
                }
            }
        }
        Map<Long, Figures> figures = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO.setScale(2);
        BigDecimal dueTotal = BigDecimal.ZERO.setScale(2);
        for (Map.Entry<Long, Acc> e : people.entrySet()) {
            Acc a = e.getValue();
            boolean hasRate = rateOn(rates.getOrDefault(a.grade, List.of()), today) != null;
            boolean shown = hasRate || a.kept;
            figures.put(e.getKey(), new Figures(a.name, ClaimController.money(a.claimed),
                    shown ? ClaimController.money(a.due) : "n/a"));
            claimedTotal = claimedTotal.add(a.claimed);
            if (shown) {
                dueTotal = dueTotal.add(a.due);
            }
        }
        return new Snapshot(figures, ClaimController.money(claimedTotal), ClaimController.money(dueTotal));
    }
}
