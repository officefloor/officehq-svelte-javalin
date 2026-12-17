-- Settle batches: a bulk settle that settles at least one claim (PENDING counts) is a batch,
-- numbered 1, 2, ... per sheet. The sheet keeps the last batch's number (0: none yet); each claim
-- settled by one keeps its number (null: never, or last settled one at a time).
-- The as-of triggers (V50) are re-created around the change: altering a table would leave its
-- trigger bound to the table's intermediate copy.
DROP TRIGGER sheet_undo;
DROP TRIGGER claim_undo;
ALTER TABLE sheet ADD COLUMN last_batch INT NOT NULL DEFAULT 0;
ALTER TABLE claim ADD COLUMN batch INT;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
