-- A period may cap the number of open claims per person: opening a claim that belongs to the period
-- (its due-by inside it) is refused while the person already has that many OPEN or PENDING claims in
-- it. NULL: no cap. Always a whole number of at least 1.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER period_undo;
ALTER TABLE period ADD COLUMN open_cap INT;
CREATE TRIGGER period_undo AFTER INSERT, UPDATE, DELETE ON period FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
