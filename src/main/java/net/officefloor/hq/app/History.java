package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a sheet held as it stood at the end of a past date: the claims, people, rates and settings
 * as every change made while the sheet's today was on or before that date left them (a later change
 * does not count, whatever date it carries). {@link #record} keeps the history: it is called inside a
 * change's transaction (by {@link Rollup#before} and {@link Rollup#audit}, and by changes that tell no
 * figures) and writes a record, stamped with the sheet's today, of every state that moved since its
 * last record. The {@code *AsOf} methods read the history back.
 */
final class History {

    private History() {
    }

    /** No date, in the text a state is written as. */
    private static final String NONE = "-";

    /** A setting cleared (a null value), in the text the settings are written as. */
    private static final String CLEARED = "~";

    /** Records, stamped with the sheet's today, every claim, person, rate and setting that moved. */
    static void record(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        recordClaims(c, sheet, today);
        recordPeople(c, sheet, today);
        recordSheet(c, sheet, "rates", rates(c, sheet), today);
        recordSheet(c, sheet, "settings", settings(c, sheet), today);
        AsOf.record(c, sheet, today);
    }

    // ---- claims ----

    private static final String CLAIM_COLUMNS =
            "person_id, amount, claim_date, status, due, stated, stated_due, due_by, deferred_until, round_date, waived, held";

    private static void recordClaims(Connection c, String sheet, LocalDate today) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_history (sheet_id, claim_id, made_on, " + CLAIM_COLUMNS + ") "
                        + "SELECT n.sheet_id, n.claim_id, n.made_on, n.person_id, n.amount, n.claim_date, n.status, n.due, "
                        + "n.stated, n.stated_due, n.due_by, n.deferred_until, n.round_date, n.waived, n.held "
                        + "FROM (SELECT cl.sheet_id AS sheet_id, cl.id AS claim_id, CAST(? AS DATE) AS made_on, "
                        + "cl.person_id AS person_id, cl.amount AS amount, cl.claim_date AS claim_date, cl.status AS status, "
                        + "cl.due AS due, cl.stated AS stated, cl.stated_due AS stated_due, cl.due_by AS due_by, "
                        + "cl.deferred_until AS deferred_until, " + ClaimController.ROUND_DATE + " AS round_date, cl.waived AS waived, cl.held AS held "
                        + "FROM claim cl WHERE cl.sheet_id = ?) n "
                        + "WHERE NOT EXISTS (SELECT 1 FROM claim_history h WHERE h.id = "
                        + "(SELECT MAX(l.id) FROM claim_history l WHERE l.sheet_id = n.sheet_id AND l.claim_id = n.claim_id) "
                        + "AND h.person_id = n.person_id AND h.amount = n.amount AND h.claim_date = n.claim_date "
                        + "AND h.status = n.status AND h.due IS NOT DISTINCT FROM n.due AND h.stated = n.stated "
                        + "AND h.stated_due IS NOT DISTINCT FROM n.stated_due AND h.due_by = n.due_by "
                        + "AND h.deferred_until IS NOT DISTINCT FROM n.deferred_until AND h.round_date = n.round_date AND h.waived = n.waived AND h.held = n.held)")) {
            ps.setDate(1, Date.valueOf(today));
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
    }

    /** A claim as it stood. */
    record Claim(long id, long personId, BigDecimal amount, LocalDate date, String status, BigDecimal due,
            boolean stated, BigDecimal statedDue, LocalDate dueBy, LocalDate deferredUntil, LocalDate roundDate,
            boolean waived, boolean held) {
    }

    /** The sheet's claims as they stood at the end of the date, by id; a claim added later is missing. */
    static Map<Long, Claim> claimsAsOf(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<Long, Claim> claims = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.claim_id, " + CLAIM_COLUMNS + " FROM claim_history h WHERE h.id IN "
                        + "(SELECT MAX(l.id) FROM claim_history l WHERE l.sheet_id = ? AND l.made_on <= ? GROUP BY l.claim_id) "
                        + "ORDER BY h.claim_id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.put(rs.getLong(1), new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3),
                            rs.getDate(4).toLocalDate(), rs.getString(5), rs.getBigDecimal(6), rs.getBoolean(7),
                            rs.getBigDecimal(8), rs.getDate(9).toLocalDate(), local(rs.getDate(10)),
                            rs.getDate(11).toLocalDate(), rs.getBoolean(12), rs.getBoolean(13)));
                }
            }
        }
        return claims;
    }

    // ---- people ----

    /** A hold as it stood: from a date to an optional to-date, both inclusive. */
    record Hold(LocalDate from, LocalDate to) {
        boolean covers(LocalDate date) {
            return !from.isAfter(date) && (to == null || !to.isBefore(date));
        }
    }

    /** A person as they stood: their retirement date (null for none), dated grades and holds. */
    record Person(LocalDate retiredFrom, List<PersonController.Dated> grades, List<Hold> holds) {
    }

    private record PersonText(LocalDate retiredFrom, String grades, String holds) {
    }

    private static void recordPeople(Connection c, String sheet, LocalDate today) throws SQLException {
        Map<Long, PersonText> now = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, retired_from FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    now.put(rs.getLong(1), new PersonText(local(rs.getDate(2)), "", ""));
                }
            }
        }
        if (now.isEmpty()) {
            return;
        }
        Map<Long, StringBuilder> grades = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, grade FROM person_grade WHERE sheet_id = ? ORDER BY person_id, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    append(grades.computeIfAbsent(rs.getLong(1), k -> new StringBuilder()),
                            text(local(rs.getDate(2))) + "|" + rs.getString(3).trim());
                }
            }
        }
        Map<Long, StringBuilder> holds = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_hold WHERE sheet_id = ? ORDER BY person_id, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    append(holds.computeIfAbsent(rs.getLong(1), k -> new StringBuilder()),
                            text(local(rs.getDate(2))) + "|" + text(local(rs.getDate(3))));
                }
            }
        }
        now.replaceAll((id, p) -> new PersonText(p.retiredFrom(), String.valueOf(grades.getOrDefault(id, new StringBuilder())),
                String.valueOf(holds.getOrDefault(id, new StringBuilder()))));
        Map<Long, PersonText> last = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.person_id, h.retired_from, h.grades, h.holds FROM person_history h WHERE h.id IN "
                        + "(SELECT MAX(l.id) FROM person_history l WHERE l.sheet_id = ? GROUP BY l.person_id)")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    last.put(rs.getLong(1), new PersonText(local(rs.getDate(2)), rs.getString(3), rs.getString(4)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_history (sheet_id, person_id, made_on, retired_from, grades, holds) VALUES (?, ?, ?, ?, ?, ?)")) {
            boolean any = false;
            for (Map.Entry<Long, PersonText> e : now.entrySet()) {
                PersonText p = e.getValue();
                if (p.equals(last.get(e.getKey()))) {
                    continue;
                }
                ps.setString(1, sheet);
                ps.setLong(2, e.getKey());
                ps.setDate(3, Date.valueOf(today));
                ps.setDate(4, p.retiredFrom() == null ? null : Date.valueOf(p.retiredFrom()));
                ps.setString(5, p.grades());
                ps.setString(6, p.holds());
                ps.addBatch();
                any = true;
            }
            if (any) {
                ps.executeBatch();
            }
        }
    }

    /** The person as they stood at the end of the date; null when they had not been added by then. */
    static Person personAsOf(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from, grades, holds FROM person_history WHERE sheet_id = ? AND person_id = ? "
                        + "AND made_on <= ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                List<PersonController.Dated> grades = new ArrayList<>();
                for (String[] f : entries(rs.getString(2))) {
                    grades.add(new PersonController.Dated(date(f[0]), f[1]));
                }
                List<Hold> holds = new ArrayList<>();
                for (String[] f : entries(rs.getString(3))) {
                    holds.add(new Hold(date(f[0]), date(f[1])));
                }
                return new Person(local(rs.getDate(1)), grades, holds);
            }
        }
    }

    // ---- rates and settings ----

    /**
     * Each rate as grade|from|to|pct, then (for a forward-only newest version, or one with older
     * versions) |after|its older versions, newest first, each pct~to~after, joined by commas.
     */
    private static String rates(Connection c, String sheet) throws SQLException {
        List<Rollup.Rate> own = new ArrayList<>(Rollup.ownRates(c, sheet));
        own.sort(java.util.Comparator.comparing(Rollup.Rate::grade)
                .thenComparing(Rollup.Rate::from, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())));
        StringBuilder s = new StringBuilder();
        for (Rollup.Rate r : own) {
            String entry = r.grade().trim() + "|" + text(r.from()) + "|" + text(r.to()) + "|" + r.pct().setScale(2).toPlainString();
            if (r.after() != null || !r.older().isEmpty()) {
                StringBuilder older = new StringBuilder();
                for (Rollup.Version v : r.older()) {
                    older.append(older.isEmpty() ? "" : ",").append(v.pct().setScale(2).toPlainString()).append('~')
                            .append(text(v.to())).append('~').append(v.after() == null ? NONE : v.after().toString());
                }
                entry += "|" + (r.after() == null ? NONE : r.after().toString()) + "|" + older;
            }
            append(s, entry);
        }
        return s.toString();
    }

    /** The policy date set (or none) first, then each dated setting with its from-date and value. */
    private static String settings(Connection c, String sheet) throws SQLException {
        StringBuilder s = new StringBuilder();
        append(s, "policy|" + text(SettingsController.policyDateSet(c, sheet)));
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting FROM setting_value WHERE sheet_id = ? ORDER BY setting_key, from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String value = rs.getString(3);
                    append(s, rs.getString(1) + "|" + rs.getDate(2).toLocalDate() + "|" + (value == null ? CLEARED : value));
                }
            }
        }
        return s.toString();
    }

    private static void recordSheet(Connection c, String sheet, String kind, String state, LocalDate today)
            throws SQLException {
        if (state.equals(lastState(c, sheet, kind, null))) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet_history (sheet_id, kind, made_on, state) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, kind);
            ps.setDate(3, Date.valueOf(today));
            ps.setString(4, state);
            ps.executeUpdate();
        }
    }

    /** The last state of a kind recorded on or before the date (any date when null); null for none. */
    private static String lastState(Connection c, String sheet, String kind, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT state FROM sheet_history WHERE sheet_id = ? AND kind = ?"
                        + (date == null ? "" : " AND made_on <= ?") + " ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, kind);
            if (date != null) {
                ps.setDate(3, Date.valueOf(date));
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's rates as they stood at the end of the date (none before the first was set). */
    static List<Rollup.Rate> ratesAsOf(Connection c, String sheet, LocalDate date) throws SQLException {
        List<Rollup.Rate> rates = new ArrayList<>();
        for (String[] f : entries(lastState(c, sheet, "rates", date))) {
            Long after = f.length > 4 && !f[4].equals(NONE) ? Long.valueOf(f[4]) : null;
            List<Rollup.Version> older = new ArrayList<>();
            if (f.length > 5 && !f[5].isEmpty()) {
                for (String v : f[5].split(",")) {
                    String[] p = v.split("~", -1);
                    older.add(new Rollup.Version(new BigDecimal(p[0]), date(p[1]), p[2].equals(NONE) ? null : Long.valueOf(p[2])));
                }
            }
            rates.add(new Rollup.Rate(f[0], new BigDecimal(f[3]), date(f[1]), date(f[2]), 0, after, List.copyOf(older)));
        }
        return rates;
    }

    /** The sheet's settings as they stood at the end of the date: its dated settings and its policy date set. */
    record Settings(SettingsController.History dated, LocalDate policyDateSet) {
    }

    /** The sheet's settings as they stood at the end of the date (the starting ones before any was set). */
    static Settings settingsAsOf(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<String, TreeMap<LocalDate, String>> values = new HashMap<>();
        LocalDate policy = null;
        for (String[] f : entries(lastState(c, sheet, "settings", date))) {
            if (f[0].equals("policy")) {
                policy = date(f[1]);
                continue;
            }
            values.computeIfAbsent(f[0], k -> new TreeMap<>()).put(date(f[1]), f[2].equals(CLEARED) ? null : f[2]);
        }
        return new Settings(new SettingsController.History(values), policy);
    }

    // ---- text ----

    private static void append(StringBuilder s, String entry) {
        if (!s.isEmpty()) {
            s.append(';');
        }
        s.append(entry);
    }

    private static List<String[]> entries(String state) {
        List<String[]> entries = new ArrayList<>();
        if (state == null || state.isEmpty()) {
            return entries;
        }
        for (String entry : state.split(";")) {
            entries.add(entry.split("\\|", -1));
        }
        return entries;
    }

    private static String text(LocalDate date) {
        return date == null ? NONE : date.toString();
    }

    private static LocalDate date(String text) {
        return text.equals(NONE) ? null : LocalDate.parse(text);
    }

    private static LocalDate local(Date date) {
        return date == null ? null : date.toLocalDate();
    }
}
