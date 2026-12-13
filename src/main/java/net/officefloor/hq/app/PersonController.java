package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The people on a sheet: listed in the order they were added, added and edited through a form. */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final java.util.regex.Pattern TERMS = java.util.regex.Pattern.compile("\\d{1,4}");

    private PersonController() {
    }

    /**
     * A person as typed in the form; on an edit, {@code version} is the version the editor loaded.
     * {@code gradeFrom} is the date the grade is recorded from (blank: the sheet's today); the first
     * grade a person is given applies from the beginning of time, whatever it says.
     */
    public record PersonForm(String name, String grade, String gradeFrom, Long version, String terms) {
    }

    /** A validated person form: its from-date null when left blank. */
    record ValidForm(String name, String grade, LocalDate gradeFrom, Long version, Integer terms) {
    }

    /**
     * A person as the screen shows them: with their claims, how many statements were taken, and the
     * last statement's due-total (null: n/a, or none taken) and date (null: none taken), and the ids
     * of their patrons (other people on the sheet). {@code grade} is the grade in force on the sheet's
     * today (null: none yet); {@code grades} every grade recorded, earliest first; {@code terms} the
     * person's own terms in days (null: none).
     */
    public record Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims,
            int statementCount, String statedTotal, String statementDate, String retiredFrom, boolean held,
            List<PersonHolds.Hold> holds, List<Long> patrons, List<PersonGrades.GradeFrom> grades, Integer terms) {

        /** The person with their holds: held when they have any. */
        Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims,
                int statementCount, String statedTotal, String statementDate, String retiredFrom,
                List<PersonHolds.Hold> holds, List<Long> patrons, List<PersonGrades.GradeFrom> grades,
                Integer terms) {
            this(id, name, grade, version, claims, statementCount, statedTotal, statementDate, retiredFrom,
                    !holds.isEmpty(), holds, patrons, grades, terms);
        }

        /** A person with a retirement date set counts as retired, whatever the date. */
        public boolean retired() {
            return retiredFrom != null;
        }

        /** Whether the sheet's today has reached the person's retirement date. */
        boolean retiredOn(LocalDate today) {
            return retiredFrom != null && !today.isBefore(LocalDate.parse(retiredFrom));
        }
    }

    /** The retire form: the date the person is retired from (blank: the sheet's today). */
    public record RetireForm(String date) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(people(c, sheet));
        }
    }

    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        ValidForm form = validate(ctx.bodyAsClass(PersonForm.class));
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            ctx.status(201).json(insert(c, sheet, user, form));
        });
    }

    /** Add a validated person to the sheet, with its audit records; refused (409) when the name is in use. */
    static Person insert(Connection c, String sheet, String user, ValidForm form) throws SQLException {
        requireUniqueName(c, sheet, form.name(), null);
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms) VALUES (?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, form.name());
            ps.setObject(3, form.terms());
            executeUnique(ps);
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            // the first grade a person is given applies from the beginning of time
            PersonGrades.record(c, sheet, id, form.grade(), null);
            List<String> fields = new ArrayList<>(List.of("name=" + form.name(), "grade=" + form.grade()));
            if (form.terms() != null) {
                fields.add("terms=" + form.terms());
            }
            Audit.change("PERSON_ADDED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            return new Person(id, form.name(), form.grade(), 0, List.of(), 0, null, null, null, List.of(), List.of(),
                    List.of(new PersonGrades.GradeFrom(form.grade(), null)), form.terms());
        }
    }

    /** The quick-add bar's input: a person's name and a claim amount. */
    public record QuickAddForm(String name, String amount) {
    }

    /**
     * Quick-add: a DRAFT claim of the amount, dated the sheet's today with an empty note, for the
     * named person (matched as names are compared: trimmed, without regard to case), who is added
     * with grade A when not on the sheet. All of it is checked before anything is written, so a
     * refusal leaves no new person and no audit record. Answers with the person as stored now.
     */
    public static void quickAdd(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        QuickAddForm body = ctx.bodyAsClass(QuickAddForm.class);
        ValidForm form = validate(new PersonForm(body == null ? null : body.name(), "A", null, null, null));
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            ClaimController.Valid claim = ClaimController.validate(
                    new ClaimController.ClaimForm(body.amount(), null, ""), SheetController.today(c, sheet));
            PeriodController.refuseIfClosed(c, sheet, claim.date());
            // quick-add names no claim to correct, so a negative amount is refused
            ClaimController.refuseBadCorrection(c, sheet, null, claim);
            Long id = idByName(c, sheet, form.name());
            String name;
            if (id == null) {
                Person added = insert(c, sheet, user, form);
                id = added.id();
                name = added.name();
            } else {
                name = person(c, sheet, id).name();
                refuseIfRetired(c, sheet, id, claim.date());
            }
            ClaimController.insert(c, sheet, user, id, name, claim);
            ctx.status(201).json(person(c, sheet, id));
        });
    }

    /** The id of the person on the sheet with this name (trimmed, case-insensitive), or null. */
    static Long idByName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    public static void update(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        ValidForm form = validate(ctx.bodyAsClass(PersonForm.class));
        Database.inTransaction(c -> {
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (form.version() == null || form.version() != current.version()) {
                // Saved by someone else since the editor loaded it: refuse, and send what is stored now.
                ctx.status(HttpStatus.PRECONDITION_FAILED).json(current);
                return;
            }
            requireUniqueName(c, sheet, form.name(), id);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, terms = ?, version = version + 1"
                            + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, form.name());
                ps.setObject(2, form.terms());
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.setLong(5, current.version());
                if (executeUnique(ps) == 0) {
                    // a save that raced past the check above
                    ctx.status(HttpStatus.PRECONDITION_FAILED).json(person(c, sheet, id));
                    return;
                }
            }
            // a save leaving the grade as the row showed it, with the from-date blank, records nothing;
            // any other records the form's grade from its from-date (blank: the sheet's today)
            if (!(form.grade().equals(current.grade()) && form.gradeFrom() == null)) {
                PersonGrades.record(c, sheet, id, form.grade(),
                        form.gradeFrom() == null ? today : form.gradeFrom());
            }
            Person saved = person(c, sheet, id);
            List<String> fields = new ArrayList<>(List.of("name=" + saved.name(), "grade=" + saved.grade()));
            // terms changed from what the row showed: their new value, empty when cleared
            if (!java.util.Objects.equals(form.terms(), current.terms())) {
                fields.add("terms=" + (form.terms() == null ? "" : form.terms()));
            }
            Audit.change("PERSON_EDITED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            ctx.json(saved);
        });
    }

    /**
     * Take the person's statement: record their due-total now, and bind every claim of theirs that
     * counts to the figure it has now (unbinding the ones that do not count). Their due-total is the
     * sum of the counting claims' figures; it is n/a when their grade has no rate in force on the
     * sheet's today, unless a counting claim has a figure (fixed, or at the grade in force on its
     * date) — as on screen.
     */
    public static void statement(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            boolean retired = current.retiredOn(today);
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            boolean figured = false;
            int counted = 0;
            try (PreparedStatement bind = c.prepareStatement(
                    "UPDATE claim SET stated = ?, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                for (ClaimController.Claim claim : current.claims()) {
                    boolean counts = claim.countsLive(current.holds(), retired);
                    // the statement binds the figure under the claim; its late charge stays live
                    BigDecimal figure = counts ? ClaimController.figure(c, sheet, current.grades(), claim) : null;
                    if (counts) {
                        counted++;
                        BigDecimal due = ClaimController.due(c, sheet, current.grades(), claim);
                        if (due != null) {
                            total = total.add(due);
                        }
                        figured |= due != null;
                    }
                    bind.setBoolean(1, counts);
                    bind.setBigDecimal(2, figure);
                    bind.setLong(3, claim.id());
                    bind.setString(4, sheet);
                    bind.executeUpdate();
                }
            }
            String gradeToday = PersonGrades.on(current.grades(), today);
            boolean rateToday = gradeToday != null && RateController.rateOn(c, sheet, gradeToday, today) != null;
            BigDecimal dueTotal = SettingsController.capped(c, sheet, rateToday || figured ? total : null);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count + 1, stated_total = ?, statement_date = ?"
                            + " WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, dueTotal);
                ps.setDate(2, Date.valueOf(today));
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (person_id, sheet_id, seq, stated_total, statement_date) VALUES (?, ?, ?, ?, ?)")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.setInt(3, current.statementCount() + 1);
                ps.setBigDecimal(4, dueTotal);
                ps.setDate(5, Date.valueOf(today));
                ps.executeUpdate();
            }
            Audit.change("STATEMENT", sheet, user, "name=" + current.name(),
                    "due-total=" + (dueTotal == null ? "n/a" : money(dueTotal)), "claims=" + counted);
            Rollup.audit(c, sheet, user, before);
            ctx.json(person(c, sheet, id));
        });
    }

    /**
     * Cancel the person's last statement: the claims it bound are live again (a figure an earlier
     * statement bound is not restored), the statement count goes down by one, and the row shows the
     * statement before it (or none). Only a steward may; refused (403) for anyone else, (409) for a
     * person with no statement.
     */
    public static void cancelStatement(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can cancel a statement");
            }
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (current.statementCount() <= 0) {
                throw new ConflictResponse("This person has no statement to cancel");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            int seq = current.statementCount();
            // the last statement bound (or unbound) every claim, so any claim still bound is bound by it
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE person_id = ? AND seq = ?")) {
                ps.setLong(1, id);
                ps.setInt(2, seq);
                ps.executeUpdate();
            }
            BigDecimal previousTotal = null;
            Date previousDate = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT stated_total, statement_date FROM statement WHERE person_id = ? AND seq = ?")) {
                ps.setLong(1, id);
                ps.setInt(2, seq - 1);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        previousTotal = rs.getBigDecimal(1);
                        previousDate = rs.getDate(2);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count - 1, stated_total = ?, statement_date = ?"
                            + " WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, previousTotal);
                ps.setDate(2, previousDate);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Audit.change("STATEMENT_CANCELLED", sheet, user, "name=" + current.name(),
                    "due-total=" + (current.statedTotal() == null ? "n/a" : current.statedTotal()));
            Rollup.audit(c, sheet, user, before);
            ctx.json(person(c, sheet, id));
        });
    }

    /**
     * Retire the person from a date (blank: the sheet's today). They count as retired at once; a
     * claim of theirs dated after it is refused from then on. Their claims keep counting.
     */
    public static void retire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        RetireForm form = ctx.bodyAsClass(RetireForm.class);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            String text = form == null || form.date() == null ? "" : form.date().trim();
            LocalDate from;
            if (text.isEmpty()) {
                from = SheetController.today(c, sheet);
            } else {
                try {
                    from = LocalDate.parse(text);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
                }
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(from));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERSON_RETIRED", sheet, user, "name=" + current.name(), "from=" + from);
            Rollup.audit(c, sheet, user, before);
            ctx.json(person(c, sheet, id));
        });
    }

    /** The hold form: the hold's from-date (blank: the sheet's today) and to-date (blank: open ended). */
    public record HoldForm(String from, String to) {
    }

    /**
     * Put the person on hold from a date (blank: the sheet's today) to an optional date; a person may
     * have several holds. Their OPEN claims dated within a hold count in no live total, unless a
     * statement binds them. Refused (400) for a date not YYYY-MM-DD, (422) for a to-date before the
     * from-date.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        HoldForm form = ctx.bodyAsClass(HoldForm.class);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            LocalDate from = holdDate(form == null ? null : form.from(), "from");
            LocalDate to = holdDate(form == null ? null : form.to(), "to");
            if (from == null) {
                from = SheetController.today(c, sheet);
            }
            if (to != null && to.isBefore(from)) {
                throw new HttpResponseException(422, "A hold's to-date is not before its from-date");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            PersonHolds.record(c, sheet, id, from, to);
            Audit.change("PERSON_HELD", sheet, user, "name=" + current.name(), "from=" + from);
            Rollup.audit(c, sheet, user, before);
            ctx.json(person(c, sheet, id));
        });
    }

    /** A hold's date as typed: null when blank. */
    private static LocalDate holdDate(String text, String which) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A hold's " + which + "-date is YYYY-MM-DD");
        }
    }

    /** The patron form: the id of the person on the sheet named as a patron. */
    public record PatronForm(Long patronId) {
    }

    /**
     * Name another person on the sheet as the person's patron: refused (422) for the person
     * themselves, (409) for someone already their patron, (404) for someone not on the sheet.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PatronForm form = ctx.bodyAsClass(PatronForm.class);
        if (form == null || form.patronId() == null) {
            throw new BadRequestResponse("A patron is required");
        }
        long patronId = form.patronId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            Person patron = person(c, sheet, patronId);
            if (current == null || patron == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (id == patronId) {
                throw new HttpResponseException(422, "A person cannot be their own patron");
            }
            if (current.patrons().contains(patronId)) {
                throw new ConflictResponse("That person is already a patron");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setLong(3, patronId);
                ps.executeUpdate();
            } catch (SQLIntegrityConstraintViolationException e) {
                throw new ConflictResponse("That person is already a patron");
            }
            Audit.change("PATRON_ADDED", sheet, user, "name=" + current.name(), "patron=" + patron.name());
            ctx.json(person(c, sheet, id));
        });
    }

    /** Every person's patron ids on the sheet, by person id, in the order they were named. */
    private static Map<Long, List<Long>> patronsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY patron_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** The person's own terms in days, or null when they have none. */
    static Integer termsOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getObject(1, Integer.class) : null;
            }
        }
    }

    /** Every retired person's retirement date on the sheet, by person id. */
    static Map<Long, LocalDate> retiredBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, LocalDate> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getDate(2).toLocalDate());
                }
            }
        }
        return out;
    }

    /** Whether the sheet's today has reached a retirement date (null: not retired). */
    static boolean retiredOn(LocalDate retiredFrom, LocalDate today) {
        return retiredFrom != null && !today.isBefore(retiredFrom);
    }

    /** Refuse (422) a claim dated after the person's retirement date. */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Date from = rs.getDate(1);
                    if (from != null && date.isAfter(from.toLocalDate())) {
                        throw new HttpResponseException(422,
                                "The person is retired from " + from.toLocalDate());
                    }
                }
            }
        }
    }

    private static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    private static String date(Date value) {
        return value == null ? null : value.toLocalDate().toString();
    }

    /** One person as stored now, with their claims; null when not on the sheet. */
    private static Person person(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, version, statement_count, stated_total, statement_date, retired_from, terms"
                        + " FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                List<PersonGrades.GradeFrom> grades = PersonGrades.of(c, sheet, id);
                return new Person(id, rs.getString(1), PersonGrades.on(grades, SheetController.today(c, sheet)),
                        rs.getLong(2), ClaimController.bySheet(c, sheet).getOrDefault(id, List.of()),
                        rs.getInt(3), money(rs.getBigDecimal(4)), date(rs.getDate(5)), date(rs.getDate(6)), PersonHolds.of(c, sheet, id),
                        patronsBySheet(c, sheet).getOrDefault(id, List.of()), grades,
                        rs.getObject(7, Integer.class));
            }
        }
    }

    private static ValidForm validate(PersonForm form) {
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        String grade = form.grade() == null ? "" : form.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        String fromText = form.gradeFrom() == null ? "" : form.gradeFrom().trim();
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A grade's from-date is YYYY-MM-DD");
            }
        }
        String termsText = form.terms() == null ? "" : form.terms().trim();
        Integer terms = null;
        if (!termsText.isEmpty()) {
            if (!TERMS.matcher(termsText).matches()) {
                throw new BadRequestResponse("A person's terms are a whole number of days, 0 or more");
            }
            terms = Integer.valueOf(termsText);
        }
        return new ValidForm(name, grade, from, form.version(), terms);
    }

    /** Refuse a name already used on the sheet by another person (case-insensitive, trimmed). */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw nameInUse();
                }
            }
        }
    }

    /** Run an insert or update; a race past {@link #requireUniqueName} is caught by the constraint. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException e) {
            throw nameInUse();
        }
    }

    private static ConflictResponse nameInUse() {
        return new ConflictResponse("That name is already in use on this sheet");
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        var claims = ClaimController.bySheet(c, sheet);
        var patrons = patronsBySheet(c, sheet);
        var grades = PersonGrades.bySheet(c, sheet);
        var holds = PersonHolds.bySheet(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, version, statement_count, stated_total, statement_date, retired_from, terms"
                        + " FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<PersonGrades.GradeFrom> mine = grades.getOrDefault(id, List.of());
                    out.add(new Person(id, rs.getString(2), PersonGrades.on(mine, today), rs.getLong(3),
                            claims.getOrDefault(id, List.of()), rs.getInt(4), money(rs.getBigDecimal(5)),
                            date(rs.getDate(6)), date(rs.getDate(7)), holds.getOrDefault(id, List.of()),
                            patrons.getOrDefault(id, List.of()), mine, rs.getObject(8, Integer.class)));
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
