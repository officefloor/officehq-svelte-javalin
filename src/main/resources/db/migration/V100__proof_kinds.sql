-- A proof has a kind, receipt or photo (receipt when none is chosen). A claim keeps its proofs count
-- and how many of them are photos; the rest are receipts.
ALTER TABLE claim ADD COLUMN proof_photos INT DEFAULT 0 NOT NULL;

-- The sheet's proof kinds: a comma separated list of kinds (receipt, photo), NULL (blank) for none.
-- Not dated. While set, a claim above the proof threshold needs at least one proof of each listed
-- kind before it can be settled or approved.
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(64);

-- Re-create the history triggers so they read the tables' columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
