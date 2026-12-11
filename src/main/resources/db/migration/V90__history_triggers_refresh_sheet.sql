-- Re-create the history triggers of the tables whose columns were changed since their trigger was
-- last created (plan by V77, sheet by V78 and V80, period_person_total by V89), so each reads its
-- table as it now is (see V69): the sheet's own row, its last batch among it, is then followed
-- again, and the sheet as of a date shows the batch number it had then.
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER plan_history;
CREATE TRIGGER plan_history AFTER INSERT, UPDATE, DELETE ON plan FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER period_person_total_history;
CREATE TRIGGER period_person_total_history AFTER INSERT, UPDATE, DELETE ON period_person_total FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
