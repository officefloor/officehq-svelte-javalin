-- The roles set on a sheet and its delegations of the steward role are followed by the row history
-- too (see V48), so the sheet as of a date shows each user in the role they had then.
CREATE TRIGGER sheet_role_history AFTER INSERT, UPDATE, DELETE ON sheet_role FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER sheet_delegation_history AFTER INSERT, UPDATE, DELETE ON sheet_delegation FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
