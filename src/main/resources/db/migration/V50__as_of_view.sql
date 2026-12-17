-- The as-of view: every change to a sheet's rows is recorded with the sheet's today when it was made
-- (made_on), as the row stood before and after it. A read as of a date undoes, inside a transaction
-- it then rolls back, every change made while the sheet's today was after that date, newest first.
CREATE TABLE undo_log (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL,
    made_on    DATE         NOT NULL,
    table_name VARCHAR(100) NOT NULL,
    op         CHAR(1)      NOT NULL CHECK (op IN ('I', 'U', 'D')),
    old_row    VARBINARY(1000000),
    new_row    VARBINARY(1000000)
);
CREATE INDEX undo_log_sheet ON undo_log (sheet_id, made_on, id);
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER rate_undo AFTER INSERT, UPDATE, DELETE ON rate FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER sheet_role_undo AFTER INSERT, UPDATE, DELETE ON sheet_role FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER claim_sequence_undo AFTER INSERT, UPDATE, DELETE ON claim_sequence FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER person_patron_undo AFTER INSERT, UPDATE, DELETE ON person_patron FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER person_grade_undo AFTER INSERT, UPDATE, DELETE ON person_grade FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER claim_log_undo AFTER INSERT, UPDATE, DELETE ON claim_log FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER person_hold_undo AFTER INSERT, UPDATE, DELETE ON person_hold FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER period_undo AFTER INSERT, UPDATE, DELETE ON period FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER period_person_total_undo AFTER INSERT, UPDATE, DELETE ON period_person_total FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER setting_value_undo AFTER INSERT, UPDATE, DELETE ON setting_value FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER sheet_permission_undo AFTER INSERT, UPDATE, DELETE ON sheet_permission FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER person_watch_undo AFTER INSERT, UPDATE, DELETE ON person_watch FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER sheet_delegation_undo AFTER INSERT, UPDATE, DELETE ON sheet_delegation FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER statement_undo AFTER INSERT, UPDATE, DELETE ON statement FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
