-- A proof has a kind, receipt or photo (receipt when none is chosen). A claim keeps how many of its
-- proofs are photos; the rest of its proofs count are receipts.
ALTER TABLE claim ADD COLUMN proof_photos INT DEFAULT 0 NOT NULL;
-- The sheet's proof kinds (not dated): a comma separated list of kinds; while set, a claim above the
-- proof threshold needs at least one proof of each listed kind before it is settled or approved.
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(100);
