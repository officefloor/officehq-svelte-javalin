-- A claim's external reference (trimmed; null: none). Unique on its sheet, ignoring case: ref_key
-- is its lower-case form.
ALTER TABLE claim ADD COLUMN ref VARCHAR(600);
ALTER TABLE claim ADD COLUMN ref_key VARCHAR(600);
CREATE UNIQUE INDEX claim_sheet_ref_key ON claim (sheet_id, ref_key);
