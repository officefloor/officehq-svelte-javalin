-- Each policy version keeps the value it set (null: blank), for the policy viewer. Versions made
-- before this keep the value recorded for their key and from-date.
ALTER TABLE policy_version ADD COLUMN setting_value VARCHAR(1000);

UPDATE policy_version pv SET setting_value = (
    SELECT sv.setting_value FROM setting_value sv
    WHERE sv.sheet_id = pv.sheet_id AND sv.setting_key = pv.setting_key AND sv.from_date = pv.from_date);

-- Re-create the history trigger so it reads the table's columns as they now are (see V69).
DROP TRIGGER policy_version_history;
CREATE TRIGGER policy_version_history AFTER INSERT, UPDATE, DELETE ON policy_version FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
