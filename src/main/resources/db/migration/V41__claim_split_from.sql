-- A claim split off another: the number of the OPEN claim it was split from. NULL: not split off
-- (the claim it was split from keeps NULL too).
ALTER TABLE claim ADD COLUMN split_from VARCHAR(120);
