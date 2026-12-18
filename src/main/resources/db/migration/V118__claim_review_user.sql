-- The user a steward assigned a REVIEW claim to (REVIEW_ASSIGNED); null when never assigned. The
-- claim keeps it once reviewed. The undo trigger is re-created around the change: altering a table
-- would leave its trigger bound to the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN review_user VARCHAR(200);
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
-- V114 (plan) and V94 (crew) altered their tables without re-creating their undo triggers, which were
-- left bound to the tables' intermediate copies; they are re-created here.
DROP TRIGGER plan_undo;
CREATE TRIGGER plan_undo AFTER INSERT, UPDATE, DELETE ON plan FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER crew_undo;
CREATE TRIGGER crew_undo AFTER INSERT, UPDATE, DELETE ON crew FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
