-- Every version a row of the sheet's figures has had: one line per insert, update or delete, in the
-- order they were made (by seq), each with the sheet's today when the change was made and the row's
-- values after it (none for a delete). It lets a statement be taken as of an earlier date: the
-- sheet as it stood then is every row's last version made while the sheet's today was on or before
-- that date. Written by History's trigger on each table it follows.
CREATE TABLE row_history (
    seq      BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    tbl      VARCHAR(40)  NOT NULL,
    row_key  VARCHAR(600) NOT NULL,
    made_on  DATE         NOT NULL,
    deleted  BOOLEAN      NOT NULL,
    image    VARBINARY
);
CREATE INDEX row_history_sheet ON row_history (sheet_id, made_on, seq);

CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER person_history AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER claim_log_history AFTER INSERT, UPDATE, DELETE ON claim_log FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER rate_history AFTER INSERT, UPDATE, DELETE ON rate FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER setting_value_history AFTER INSERT, UPDATE, DELETE ON setting_value FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER period_history AFTER INSERT, UPDATE, DELETE ON period FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER period_person_total_history AFTER INSERT, UPDATE, DELETE ON period_person_total FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER statement_history AFTER INSERT, UPDATE, DELETE ON statement FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER person_grade_history AFTER INSERT, UPDATE, DELETE ON person_grade FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER person_hold_history AFTER INSERT, UPDATE, DELETE ON person_hold FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER person_patron_history AFTER INSERT, UPDATE, DELETE ON person_patron FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER person_watch_history AFTER INSERT, UPDATE, DELETE ON person_watch FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
