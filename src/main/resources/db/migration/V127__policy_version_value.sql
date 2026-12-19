-- Each policy version keeps the value saved with it, so the versions can be shown.
ALTER TABLE policy_version ADD COLUMN setting_value VARCHAR(40);
-- The versions made so far take the value recorded for their key on their from-date.
UPDATE policy_version v SET setting_value = (
    SELECT s.setting_value FROM sheet_setting s
    WHERE s.sheet_id = v.sheet_id AND s.setting_key = v.setting_key AND s.from_date = v.from_date);
