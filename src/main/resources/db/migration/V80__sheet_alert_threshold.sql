-- The sheet's alert threshold (two decimals; NULL: blank, off; not dated). A person whose due-total
-- crosses from at or below it to above it writes an ALERT line after the change's rollup lines.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(14, 2);
