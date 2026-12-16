-- A claim's external reference (trimmed; null: none), and its key without regard to case: a
-- reference is used at most once on a sheet.
ALTER TABLE claim ADD COLUMN ref VARCHAR(200);
ALTER TABLE claim ADD COLUMN ref_key VARCHAR(200);
CREATE UNIQUE INDEX claim_sheet_ref_key ON claim (sheet_id, ref_key);
