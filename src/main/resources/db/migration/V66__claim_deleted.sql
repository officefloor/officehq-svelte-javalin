-- A DRAFT claim may be deleted: it is kept as DELETED, counting nowhere, and may be restored to a
-- DRAFT on the same sheet-today it was deleted.
ALTER TABLE claim DROP CONSTRAINT claim_status_known;
ALTER TABLE claim ADD CONSTRAINT claim_status_known
    CHECK (status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
