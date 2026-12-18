-- A claim whose due is above the sheet's review threshold (setting_value 'review-threshold', dated
-- like the floor) in force on its date goes to REVIEW when opened, unnumbered, until a steward
-- reviews it (OPEN, numbered then). A REVIEW claim counts in no total and can be voided.
ALTER TABLE claim DROP CONSTRAINT claim_status_check;
ALTER TABLE claim ADD CONSTRAINT claim_status_check
    CHECK (status IN ('DRAFT', 'OPEN', 'PENDING', 'REVIEW', 'SETTLED', 'VOID', 'DELETED'));
