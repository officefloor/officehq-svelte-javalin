-- The sheet's alert threshold: an amount with two decimals; a person whose due-total crosses from
-- at or below it (or none) to above it is reported by an ALERT line. NULL (blank) means off. Not dated.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(15, 2);
