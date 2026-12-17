-- The sheet's alert threshold: an amount with two decimals (blank, NULL, means off), not dated. A
-- change that takes a person's due-total from at or below it (or none) to above it writes an ALERT line.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(14, 2);
