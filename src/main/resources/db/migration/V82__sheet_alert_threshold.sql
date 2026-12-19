-- The sheet's alert threshold: a person whose due-total goes from at or below it (or no due-total)
-- to above it is audited with an ALERT line (two decimals); null for off. Not dated.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(12, 2);
