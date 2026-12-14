-- A claim's external reference (trimmed; null when none) and its key (the reference lower-cased):
-- no two claims of a sheet share a reference, compared without regard to case.
ALTER TABLE claim ADD COLUMN ref VARCHAR(600);
ALTER TABLE claim ADD COLUMN ref_key VARCHAR(600);
CREATE UNIQUE INDEX claim_ref_key ON claim (sheet_id, ref_key);
