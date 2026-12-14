package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

/**
 * A person's statement: records their due-total at that moment and binds each of their claims that
 * counts (see {@link Rollup#COUNTS}: an OPEN claim dated within one of the person's holds counts only
 * while a statement already binds it) to the figure it has then; their other claims are unbound (live again).
 */
public final class StatementController {

    private StatementController() {
    }

    /** The person after the statement, and their claims newest first. */
    record Result(PersonController.Person person, List<ClaimController.Claim> claims) {
    }

    /** POST /api/sheets/{id}/people/{personId}/statement -> {person, claims}. */
    public static void take(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                PersonController.Person person = PersonController.find(c, sheet, personId);
                if (person == null) {
                    throw new NotFoundResponse("no such person");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                String dueTotal;
                int counted = 0;
                try {
                    BigDecimal sum = BigDecimal.ZERO.setScale(2);
                    boolean fixedFigure = false;
                    SettingController.Late late = SettingController.late(c, sheet);
                    try (PreparedStatement read = c.prepareStatement(
                            "SELECT id, amount, claim_date, status, settled_due, stated_due, " + SettingController.ROUND_DATE
                                    + ", due_by, " + Rollup.COUNTS + ", stated, stated_na FROM claim "
                                    + "WHERE sheet_id = ? AND person_id = ? FOR UPDATE");
                            PreparedStatement bind = c.prepareStatement(
                                    "UPDATE claim SET stated = ?, stated_due = ?, stated_na = ? WHERE id = ?")) {
                        read.setString(1, sheet);
                        read.setLong(2, personId);
                        try (ResultSet rs = read.executeQuery()) {
                            while (rs.next()) {
                                String status = rs.getString(4);
                                boolean counts = rs.getBoolean(9);
                                BigDecimal figure = null;
                                boolean na = false;
                                if (counts) {
                                    counted++;
                                    BigDecimal settled = rs.getBigDecimal(5);
                                    // a PENDING claim is not bound: its live figure
                                    BigDecimal stated = "PENDING".equals(status) ? null : rs.getBigDecimal(6);
                                    boolean boundNa = ClaimController.boundNa(status, rs.getBoolean(10), rs.getBoolean(11));
                                    figure = settled != null ? settled
                                            : stated != null ? stated
                                            : boundNa ? null
                                            : ClaimController.currentDue(c, sheet, personId, rs.getBigDecimal(2),
                                                    rs.getDate(3).toLocalDate(), rs.getDate(7).toLocalDate());
                                    // with no figure because the rate that would apply has
                                    // ended, the statement binds n/a
                                    na = figure == null && (boundNa || ClaimController.rateEnded(c, sheet,
                                            personId, rs.getDate(3).toLocalDate()));
                                    if (figure != null) {
                                        // the statement binds the figure; the late charge stays live
                                        sum = sum.add(settled != null ? figure
                                                : late.withCharge(status, rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate(), figure));
                                        // a figure fixed, or worked out under a grade other than
                                        // the one in force today, or under a rate in force on a
                                        // date up to today, keeps the due-total a figure
                                        fixedFigure |= settled != null || stated != null
                                                || !java.util.Objects.equals(
                                                        PersonController.gradeOn(c, personId,
                                                                rs.getDate(3).toLocalDate()),
                                                        PersonController.gradeOn(c, personId, today))
                                                || !rs.getDate(3).toLocalDate().isAfter(today);
                                    }
                                }
                                bind.setBoolean(1, counts);
                                bind.setBigDecimal(2, figure);
                                bind.setBoolean(3, na);
                                bind.setLong(4, rs.getLong(1));
                                bind.addBatch();
                            }
                        }
                        bind.executeBatch();
                    }
                    boolean rateToday = ClaimController.currentDue(c, sheet, personId, BigDecimal.ONE, today, today) != null;
                    dueTotal = !rateToday && !fixedFigure ? "n/a"
                            : ClaimController.money(SettingController.capped(sum, SettingController.cap(c, sheet)));
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO statement (sheet_id, person_id, taken_on, due_total, taken_by) "
                                    + "VALUES (?, ?, ?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.setDate(3, Date.valueOf(today));
                        ps.setString(4, dueTotal);
                        ps.setString(5, user);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("STATEMENT sheet=" + sheet + " by=" + user + " name=" + person.name()
                        + " due-total=" + dueTotal + " claims=" + counted);
                Rollup.record(c, sheet, user, before);
                ctx.json(new Result(PersonController.find(c, sheet, personId),
                        ClaimController.claimsOf(c, sheet, personId)));
            }
        }
    }
}
