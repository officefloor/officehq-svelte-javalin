-- A claim's external reference (surrounding spaces removed); null when none. A reference is used
-- at most once on a sheet, compared without regard to case: the app checks it before writing.
ALTER TABLE claim ADD COLUMN ref VARCHAR(200);
