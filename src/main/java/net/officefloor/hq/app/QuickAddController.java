package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.regex.Pattern;

/**
 * The quick-add bar: a name and an amount make a DRAFT claim dated the sheet's entry date (while set, else its today) with an empty
 * note for the named person (matched as person names are: trimmed, without regard to case). A name
 * not on the sheet adds the person first, with the sheet's default grade (A when none is set). The whole quick-add is one transaction, and
 * every check is made before anything is written, so a refusal stores and audits nothing.
 */
public final class QuickAddController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");


    private QuickAddController() {
    }

    record QuickAdd(String sheet, String user, String name, String amount) {
    }

    /** The result: the person (new or found) and the new claim. */
    record Added(PersonController.Person person, boolean personAdded, ClaimController.Claim claim) {
    }

    /** POST /api/quick-add {sheet, user, name, amount} -> {person, personAdded, claim}. */
    public static void add(Context ctx) throws SQLException {
        QuickAdd body = ctx.bodyAsClass(QuickAdd.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        String amountText = trimmed(body.amount());
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount must be a number of 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet);
                LocalDate date = SheetController.entryDate(c, sheet); // the entry date while set, else today
                PersonController.Person person = find(c, sheet, name);
                String newGrade = SettingsController.defaultGrade(c, sheet); // a new person's grade
                // The claim belongs to the period of its due-by: the terms it gets in business days after its date (a new
                // person's are those of the grade they are added at). Worked out before anything is written.
                int terms = person != null ? SettingsController.terms(c, sheet, person.id(), date)
                        : DatedSettings.of(c, sheet).termsOf(newGrade, DatedSettings.of(c, sheet).today());
                LocalDate dueBy = HolidayController.dueBy(c, sheet, date, terms);
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                if (person != null) {
                    PersonController.refuseIfRetired(c, person.id(), sheet, date);
                }
                boolean personAdded = person == null;
                if (personAdded && PersonController.usedInTree(c, sheet, name, null)) {
                    throw new ConflictResponse("That name is already in use on a sheet of this sheet's tree");
                }
                if (personAdded) {
                    long id;
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person (sheet_id, name, grade, added_on) VALUES (?, ?, ?, (SELECT s.today FROM sheet s WHERE s.id = ?))",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, sheet);
                        ps.setString(2, name);
                        ps.setString(3, newGrade);
                        ps.setString(4, sheet);
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            id = keys.getLong(1);
                        }
                    }
                    person = new PersonController.Person(id, name, newGrade, 0,
                            new StatementController.Summary(0, null, null), null, Holds.NONE, java.util.List.of(),
                            java.util.List.of(new Grades.Shown(newGrade, null)));
                    Audit.record("PERSON_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " grade=" + newGrade);
                    rollup.audit(c, sheet, user);
                    rollup = Rollup.of(c, sheet);
                }
                long claimId;
                boolean late = PeriodController.softClosed(c, sheet, dueBy);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, terms) VALUES (?, ?, ?, ?, '', ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, person.id());
                    ps.setBigDecimal(3, amount);
                    ps.setDate(4, Date.valueOf(date));
                    ps.setDate(5, Date.valueOf(dueBy));
                    ps.setBoolean(6, late);
                    ps.setInt(7, terms);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        claimId = keys.getLong(1);
                    }
                }
                ClaimLog.Entry drafted = ClaimLog.write(c, sheet, claimId, "DRAFT", user);
                Audit.record("CLAIM_ADDED sheet=" + sheet + " by=" + user + " person=" + person.name()
                        + " amount=" + ClaimController.money(amount) + " date=" + date);
                if (late) {
                    Audit.record("LATE_ENTRY sheet=" + sheet + " by=" + user + " person=" + person.name()
                            + " amount=" + ClaimController.money(amount) + " date=" + date);
                }
                rollup.audit(c, sheet, user);
                c.commit();
                ctx.json(new Added(person, personAdded, new ClaimController.Claim(claimId, person.id(),
                        ClaimController.money(amount), date.toString(), "", "DRAFT", null, null, null, false, null, null, dueBy.toString(), java.util.List.of(drafted)).withLateEntry(late).withRef("")));
            } catch (SQLException e) {
                c.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictResponse("That name is already in use on this sheet");
                }
                throw e;
            }
        }
    }

    /** The person on the sheet with this name or alias, compared without regard to case; null when there is none. */
    private static PersonController.Person find(Connection c, String sheet, String name) throws SQLException {
        Long found = PersonController.findByNameOrAlias(c, sheet, name);
        if (found == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version, retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, found);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Grades grades = Grades.of(c, rs.getLong(1), sheet);
                return new PersonController.Person(rs.getLong(1), rs.getString(2), grades.on(today(c, sheet)), rs.getInt(4), null,
                        rs.getDate(5) == null ? null : rs.getDate(5).toLocalDate().toString(), Holds.of(c, rs.getLong(1)),
                        PersonController.patrons(c, rs.getLong(1)), grades.shown())
                        .withTerms(PersonController.termsOn(c, rs.getLong(1), sheet, today(c, sheet)))
                        .withContact(PersonController.contactOf(c, rs.getLong(1), sheet))
                        .withAliases(PersonController.aliasesOf(c, rs.getLong(1)))
                        .withTags(PersonController.tagsOf(c, rs.getLong(1), sheet))
                        .withRetirements(PersonController.retirementsOf(c, rs.getLong(1)));
            }
        }
    }

    private static LocalDate today(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
