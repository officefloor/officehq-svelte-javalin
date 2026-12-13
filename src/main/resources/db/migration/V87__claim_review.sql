-- A claim whose due is above the review threshold in force on its date goes to REVIEW when opened,
-- with no number yet, until a steward reviews it (OPEN). A REVIEW claim counts in no total. The status
-- column is rebuilt with the wider check because H2 gave its check a generated name.
ALTER TABLE claim ADD COLUMN new_status VARCHAR(10) NOT NULL DEFAULT 'DRAFT'
    CHECK (new_status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED', 'REVIEW'));
UPDATE claim SET new_status = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN new_status RENAME TO status;
