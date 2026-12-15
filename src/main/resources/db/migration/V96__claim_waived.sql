-- A steward may waive an OPEN or PENDING claim's late charge: from then on the claim bears no late charge,
-- whatever its overdue state. waived_on is the sheet's today when it was waived (null while not waived).
ALTER TABLE claim ADD COLUMN waived BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN waived_on DATE;
