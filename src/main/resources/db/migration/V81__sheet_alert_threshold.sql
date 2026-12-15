-- A sheet's alert threshold (null: off): an amount, two decimals, not dated. After a change's rollup lines, each
-- person whose due-total went from at or below it (or none) to above it is audited with an ALERT line.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(19, 2);
