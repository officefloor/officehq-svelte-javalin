-- A claim a clerk settles while its due is above the clerk limit waits as PENDING for a steward:
-- approved it becomes SETTLED, rejected it goes back to OPEN. A PENDING claim may also be voided.
ALTER TABLE claim DROP CONSTRAINT claim_status_known;
ALTER TABLE claim ADD CONSTRAINT claim_status_known
    CHECK (status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
