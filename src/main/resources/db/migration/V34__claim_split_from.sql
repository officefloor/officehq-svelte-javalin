-- A claim split off an OPEN claim names, by number, the claim it was split from (split_from; NULL
-- for any other claim, including the original).
ALTER TABLE claim ADD COLUMN split_from VARCHAR(200);
