-- A claim's external reference: stored trimmed, NULL when it has none. A reference is used at
-- most once per sheet, compared without regard to case; ref_key is the comparison form the
-- unique index enforces (NULLs, claims without one, never clash).
ALTER TABLE claim ADD COLUMN ext_ref VARCHAR(500);
ALTER TABLE claim ADD COLUMN ref_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(ext_ref));
CREATE UNIQUE INDEX claim_sheet_ref ON claim (sheet_id, ref_key);
