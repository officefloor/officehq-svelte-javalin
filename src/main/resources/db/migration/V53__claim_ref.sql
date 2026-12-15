-- A claim's external reference (surrounding spaces removed); null when it has none. It is unique on its sheet,
-- compared without regard to case.
ALTER TABLE claim ADD COLUMN ext_ref VARCHAR(255);
ALTER TABLE claim ADD COLUMN ext_ref_key VARCHAR(255) GENERATED ALWAYS AS (LOWER(ext_ref));
CREATE UNIQUE INDEX claim_ext_ref_unique ON claim (sheet_id, ext_ref_key);
