-- A steward may waive an OPEN or PENDING claim's late charge, once: the sheet's today it was waived on.
-- From then on the claim bears no late charge, whatever its overdue state. Null: not waived.
ALTER TABLE claim ADD COLUMN waived_on DATE;
