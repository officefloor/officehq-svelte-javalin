-- A person's position in the list: people are listed by it (lowest first); a new person goes to the
-- end; moving a person up or down swaps them with the neighbour. Existing people keep the order
-- they were added in.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER person_undo;
ALTER TABLE person ADD COLUMN list_position BIGINT NOT NULL DEFAULT 0;
UPDATE person SET list_position = id;
CREATE INDEX person_sheet_position ON person (sheet_id, list_position, id);
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
