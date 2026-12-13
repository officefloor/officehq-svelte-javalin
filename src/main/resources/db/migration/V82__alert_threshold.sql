-- The sheet's alert threshold (null: off), not dated: a person whose due-total crosses above it is told by an ALERT line.
ALTER TABLE sheet ADD COLUMN alert_threshold DECIMAL(14, 2);
