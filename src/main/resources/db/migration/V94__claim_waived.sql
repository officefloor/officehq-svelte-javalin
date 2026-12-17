-- A steward may waive a claim's late charge: a waived claim bears no late charge from then on.
ALTER TABLE claim ADD COLUMN waived BOOLEAN NOT NULL DEFAULT FALSE;
