-- A claim's status: DRAFT -> OPEN -> SETTLED, and DRAFT or OPEN -> VOID.
ALTER TABLE claim ADD COLUMN status VARCHAR(10) DEFAULT 'DRAFT' NOT NULL;
ALTER TABLE claim ADD CONSTRAINT claim_status_known CHECK (status IN ('DRAFT', 'OPEN', 'SETTLED', 'VOID'));
