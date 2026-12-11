package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * A draft claim's lines, kept in the claim's {@code lines} column: one per line of text, as
 * {@code <label> TAB <qty> TAB <unit>}, oldest first. With lines, the claim's amount is the
 * quantities times the unit amounts added up.
 */
final class ClaimLines {

    /** One line: a label, a whole quantity of at least 1 and a unit amount with two decimals. */
    record Line(String label, int qty, BigDecimal unit) {

        String stored() {
            return label + "\t" + qty + "\t" + unit.toPlainString();
        }

        String shown() {
            return label + " " + qty + " x " + unit.toPlainString();
        }
    }

    private ClaimLines() {
    }

    /** The stored lines (null or empty: none). */
    static List<Line> parse(String text) {
        List<Line> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return lines;
        }
        for (String row : text.split("\n")) {
            String[] parts = row.split("\t", -1);
            lines.add(new Line(parts[0], Integer.parseInt(parts[1]), new BigDecimal(parts[2])));
        }
        return lines;
    }

    /** The stored lines as the screen shows them. */
    static List<String> shown(String text) {
        return parse(text).stream().map(Line::shown).toList();
    }

    /** The lines as they are stored. */
    static String stored(List<Line> lines) {
        return String.join("\n", lines.stream().map(Line::stored).toList());
    }

    /** The quantities times the unit amounts, added up. */
    static BigDecimal total(List<Line> lines) {
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        for (Line line : lines) {
            sum = sum.add(line.unit().multiply(BigDecimal.valueOf(line.qty())));
        }
        return sum.setScale(2);
    }
}
