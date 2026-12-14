-- A claim's proofs count: raised by one at a time while the claim is DRAFT, OPEN or PENDING. A claim
-- whose due is above the proof threshold in force on its date cannot be settled or approved while it is 0.
ALTER TABLE claim ADD COLUMN proofs INT DEFAULT 0 NOT NULL;
