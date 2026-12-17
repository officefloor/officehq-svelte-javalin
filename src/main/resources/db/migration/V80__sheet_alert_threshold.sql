-- The sheet's alert threshold (two decimals, not dated); NULL when blank (off). A person whose
-- due-total crosses from at or below it to above it is reported by an ALERT audit line.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(19, 2);
