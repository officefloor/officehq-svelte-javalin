-- V81 added a column to sheet (and V74 changed person_alias) without re-creating their undo triggers,
-- which H2 then bound to the tables' intermediate copies. Re-created here, after the last change to
-- either table, so each reads its table's columns as they now are.
DROP TRIGGER sheet_undo;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER person_alias_undo;
CREATE TRIGGER person_alias_undo AFTER INSERT, UPDATE, DELETE ON person_alias FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
