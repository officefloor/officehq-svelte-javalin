-- Closing (or soft-closing) a period also fixes each person's carried figure for it at that moment,
-- beside their due-total for it; reopening removes the row, so both are live again. Null on a row
-- fixed before this column existed.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(14, 2);
