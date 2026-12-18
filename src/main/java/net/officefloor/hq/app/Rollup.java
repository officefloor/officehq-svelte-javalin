package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The rollup audit: every change that moves a person's claimed or due-total is followed in the
 * audit, after the change's own lines, by a ROLLUP line per person whose figures moved (in the
 * order they were added; a new person counts as moved), then a TOTALS line when the sheet's
 * claimed-total or due-total moved. Figures are worked out as the front end shows them.
 *
 * A change is wrapped with {@link #tracked(Handler)} where it is registered in {@code Application}:
 * the sheet's figures are read before and after it, under a per-sheet lock so the lines of
 * concurrent changes on the same sheet do not interleave.
 */
public final class Rollup {

    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private Rollup() {
    }

    /** A person's figures: claimed (two decimals) and due-total (two decimals or n/a). */
    private record Figures(String name, String claimed, String dueTotal) {
    }

    /** The sheet's figures: each person's by id in the order added, and the sheet's totals. */
    private record Snapshot(Map<Long, Figures> people, String claimedTotal, String dueTotal) {
    }

    /** Wraps a change's handler so its rollup lines follow it in the audit. */
    public static Handler tracked(Handler change) {
        return ctx -> {
            String user = SheetController.user(ctx);
            String sheet = SheetController.sheetId(ctx);
            synchronized (LOCKS.computeIfAbsent(sheet, k -> new Object())) {
                Snapshot before = snapshot(sheet);
                change.handle(ctx);
                record(sheet, user, before, snapshot(sheet));
            }
        };
    }

    private static void record(String sheet, String user, Snapshot before, Snapshot after) {
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was != null && was.claimed().equals(now.claimed()) && was.dueTotal().equals(now.dueTotal())) {
                continue;
            }
            Audit.record("ROLLUP sheet=" + sheet + " by=" + user + " person=" + now.name()
                    + " claimed=" + now.claimed() + " due-total=" + now.dueTotal());
        }
        if (!Objects.equals(before.claimedTotal(), after.claimedTotal())
                || !Objects.equals(before.dueTotal(), after.dueTotal())) {
            Audit.record("TOTALS sheet=" + sheet + " by=" + user + " claimed-total=" + after.claimedTotal()
                    + " due-total=" + after.dueTotal());
        }
    }

    private static Snapshot snapshot(String sheet) throws SQLException {
        Map<Long, Figures> people = new LinkedHashMap<>();
        long claimedTotal = 0;
        long dueTotal = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today;
            try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return new Snapshot(people, cents(0), cents(0));
                    }
                    today = rs.getDate(1).toLocalDate();
                }
            }
            Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long id = rs.getLong(1);
                        List<StatementController.Rate> rates = StatementController.rates(c, sheet, rs.getString(3));
                        long claimed = 0;
                        long due = 0;
                        boolean kept = false;
                        for (ClaimController.Claim claim : claims.getOrDefault(id, List.of())) {
                            if (!claim.status().equals("OPEN") && !claim.status().equals("SETTLED")) {
                                continue;
                            }
                            claimed += toCents(new BigDecimal(claim.amount()));
                            if (claim.settledDue() != null || (claim.stated() && claim.statedDue() != null)) {
                                kept = true;
                            }
                            BigDecimal figure = StatementController.figure(claim, rates);
                            if (figure != null) {
                                due += toCents(figure);
                            }
                        }
                        boolean na = !kept && StatementController.rateOn(rates, today) == null;
                        claimedTotal += claimed;
                        if (!na) {
                            dueTotal += due;
                        }
                        people.put(id, new Figures(rs.getString(2), cents(claimed), na ? "n/a" : cents(due)));
                    }
                }
            }
        }
        return new Snapshot(people, cents(claimedTotal), cents(dueTotal));
    }

    private static long toCents(BigDecimal value) {
        return value.movePointRight(2).longValueExact();
    }

    private static String cents(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }
}
