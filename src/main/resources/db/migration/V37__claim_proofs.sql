-- A claim's proofs count: raised by one at a time on a claim that is not SETTLED or VOID (and not
-- in a closed period). A claim whose due is above the proof threshold in force on its date cannot
-- be settled or approved while its proofs count is 0.
ALTER TABLE claim ADD COLUMN proofs INT DEFAULT 0 NOT NULL;
