-- The user who last edited a claim (through the claim form or the row's amount entry); null when it
-- was never edited. Four eyes: like its opener, that user cannot settle or approve it.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(200);
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
