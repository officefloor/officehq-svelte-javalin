-- An OPEN or PENDING claim can be held and released. While held it leaves every live total as a held
-- person's claims do: it counts in none, unless already bound by a statement (its bound figure stays in).
-- The undo trigger is re-created around the change: altering a table would leave its trigger bound to
-- the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
