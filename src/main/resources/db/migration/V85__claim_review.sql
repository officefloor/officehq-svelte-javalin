-- A claim whose due is above the sheet's review threshold in force on its date (a dated setting,
-- review-threshold; blank: none) goes to REVIEW when opened instead of OPEN, unnumbered, with its
-- opener recorded. A steward's review makes it OPEN (and numbers it then). A REVIEW claim counts in no
-- total, cannot be edited, settled or split, and can be voided.
ALTER TABLE claim ADD COLUMN status_new VARCHAR(10) NOT NULL DEFAULT 'DRAFT'
    CHECK (status_new IN ('DRAFT', 'OPEN', 'REVIEW', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
UPDATE claim SET status_new = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_new RENAME TO status;
