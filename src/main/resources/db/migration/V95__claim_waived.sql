-- A steward can waive an OPEN or PENDING claim's late charge: a waived claim bears no late charge
-- from then on, whatever its overdue state.
ALTER TABLE claim ADD COLUMN waived BOOLEAN DEFAULT FALSE NOT NULL;
