-- A proof has a kind, receipt or photo (receipt when none is chosen). The claim keeps its total
-- proofs count; proof_photos is how many of them are photos (the rest are receipts).
ALTER TABLE claim ADD COLUMN proof_photos INT DEFAULT 0 NOT NULL;
-- Proof kinds (a comma separated list of kinds; NULL is blank: none; not dated): while set, a
-- claim due above the proof threshold needs at least one proof of each listed kind before it can
-- be settled or approved.
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(200);
