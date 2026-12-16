-- A claim whose due is above the review threshold in force on its date (a dated setting,
-- review-threshold) goes to REVIEW when opened: counted in no total, unnumbered, until a steward
-- reviews it (then OPEN, with its number).
ALTER TABLE claim DROP CONSTRAINT claim_status;
ALTER TABLE claim ADD CONSTRAINT claim_status CHECK (status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED', 'REVIEW'));
