-- A claim split off another OPEN claim names, by number, the claim it was split from. NULL for any
-- other claim (the original of a split names nothing).
ALTER TABLE claim ADD COLUMN split_from VARCHAR(255);
