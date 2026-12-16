-- A claim split off another OPEN claim names the original's number; NULL for any other claim.
ALTER TABLE claim ADD COLUMN split_from VARCHAR(250);
