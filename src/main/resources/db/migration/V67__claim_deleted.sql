-- A DRAFT claim can be deleted (status DELETED, counted nowhere) and, on the same sheet-today,
-- restored to DRAFT.
ALTER TABLE claim DROP CONSTRAINT claim_status;
ALTER TABLE claim ADD CONSTRAINT claim_status CHECK (status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
