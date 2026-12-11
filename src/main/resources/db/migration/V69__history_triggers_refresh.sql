-- Re-create the history triggers of the tables whose columns were changed since their trigger was
-- created (sheet by V64-V65, claim by V66, pool_member by V67, person by V68), so each reads its
-- table as it now is: H2 leaves a trigger on an altered table bound to the rebuilt copy's name and
-- columns, and such a trigger records nothing for its sheet (or leaves the new columns out).
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER pool_member_history;
CREATE TRIGGER pool_member_history AFTER INSERT, UPDATE, DELETE ON pool_member FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER person_history;
CREATE TRIGGER person_history AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
