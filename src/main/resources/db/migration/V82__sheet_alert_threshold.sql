-- The sheet's alert threshold: two decimals, or NULL (off). Not dated. A change that moves a
-- person's due-total from at or below it (or none) to above it writes an ALERT line.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(14, 2) NULL;
