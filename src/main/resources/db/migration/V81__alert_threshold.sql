-- The sheet's alert threshold (two decimals; null: off; not dated). A person whose due-total crosses
-- from at or below it (or none) to above it in a change gets an ALERT line after the rollup lines.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(19, 2);
