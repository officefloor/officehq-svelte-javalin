-- The sheet's policy versions: every change to a policy setting (the rounding mode, the floor, the
-- cap, the terms, the late percent or the clerk limit) is the sheet's next version, numbered from 1
-- in the order made (by id). Each keeps the from-date its value took effect from; a version with no
-- from-date (null) counts on every date. Followed by History, so the sheet as of a date has only
-- the versions made by then.
CREATE TABLE policy_version (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL,
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE
);
CREATE INDEX policy_version_sheet ON policy_version (sheet_id, id);

-- The settings already recorded each count as one version, in from-date order.
INSERT INTO policy_version (sheet_id, setting_key, from_date)
    SELECT sheet_id, setting_key, from_date FROM setting_value
    WHERE setting_key IN ('rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit')
    ORDER BY sheet_id, from_date, setting_key;

CREATE TRIGGER policy_version_history AFTER INSERT, UPDATE, DELETE ON policy_version FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
