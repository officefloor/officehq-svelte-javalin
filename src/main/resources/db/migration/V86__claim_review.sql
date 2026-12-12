-- A claim whose due is above the sheet's review threshold (a dated setting, kept in setting_dated)
-- goes to REVIEW when opened, until a steward reviews it (to OPEN). The status check gains REVIEW:
-- the column is replaced by one with the new check, as in V69.
ALTER TABLE claim ADD COLUMN new_status VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (new_status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED', 'REVIEW'));
UPDATE claim SET new_status = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN new_status RENAME TO status;
