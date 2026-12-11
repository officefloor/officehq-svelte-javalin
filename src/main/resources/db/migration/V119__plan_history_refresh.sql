-- Re-create the plan history trigger so it reads the plan table's columns as they now are
-- (V114 added target_sheet without it, leaving a plan's rows out of the sheet as of a date).
DROP TRIGGER plan_history;
CREATE TRIGGER plan_history AFTER INSERT, UPDATE, DELETE ON plan FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
