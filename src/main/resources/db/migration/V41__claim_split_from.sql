-- A claim split off another OPEN claim names the number of the claim it was split from; null for
-- every other claim (including the claim it was split from).
ALTER TABLE claim ADD COLUMN split_from VARCHAR(600);
