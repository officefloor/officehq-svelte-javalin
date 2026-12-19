-- A proof has a kind, receipt or photo, chosen when it is added (receipt when none is chosen). The
-- claim keeps its proofs count; photo_proofs is how many of them are photos, the rest are receipts.
ALTER TABLE claim ADD COLUMN photo_proofs INT DEFAULT 0 NOT NULL;
-- The sheet's proof kinds (not dated): a comma separated list of kinds; while set, a claim above
-- the proof threshold needs at least one proof of each listed kind before it can be settled or
-- approved. Null or empty: none.
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(64);
