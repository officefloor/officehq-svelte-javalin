-- Sheet-wide claim numbers now restart each fiscal year: FY<yyyy>-<n>, the sequence for each fiscal
-- year kept in claim_sequence under the key FY<yyyy> (per-period keys are period ids or X). Numbers
-- already given (and sheet.last_claim_number) stay as they are.
--
-- V78 and V79 altered plan and sheet without re-creating their undo triggers, which H2 then bound to
-- its temporary copy of the table; re-create them so the as-of view records those tables by name.
DROP TRIGGER plan_undo;
CREATE TRIGGER plan_undo AFTER INSERT, UPDATE, DELETE ON plan FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER sheet_undo;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
