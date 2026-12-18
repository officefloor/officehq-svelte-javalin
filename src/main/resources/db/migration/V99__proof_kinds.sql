-- A proof has a kind, receipt or photo (receipt when none is chosen). A claim's proofs count stays the
-- total; proof_photos counts those of them that are photos (the rest are receipts).
-- The sheet's proof kinds (a comma separated list of kinds, blank, NULL, for none; not dated): while set,
-- a claim whose due is above the proof threshold needs at least one proof of each listed kind before it
-- can be settled or approved.
-- The undo triggers are re-created around the changes, as in V95.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(100);
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN proof_photos INT DEFAULT 0 NOT NULL;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
