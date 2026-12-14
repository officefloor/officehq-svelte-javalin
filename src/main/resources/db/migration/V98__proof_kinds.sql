-- A proof has a kind, receipt or photo, chosen when it is added (receipt when none is chosen). The
-- claim keeps its proofs count; proofs_photo counts its photos, and the rest are receipts.
ALTER TABLE claim ADD COLUMN proofs_photo INT DEFAULT 0 NOT NULL;
-- The sheet's proof kinds (a comma separated list of kinds; null: none; not dated). While set, a claim
-- whose due is above the proof threshold needs at least one proof of each listed kind before it can be
-- settled or approved.
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(100);
