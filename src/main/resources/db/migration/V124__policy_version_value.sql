-- Each policy version keeps the value its change set (NULL: blank), so the versions can be listed
-- as <version> <from-date> <key>=<value>. The versions already made take the value recorded for
-- their key from their from-date.
ALTER TABLE policy_version ADD COLUMN setting_value VARCHAR(40);
UPDATE policy_version pv SET setting_value = (
    SELECT sd.setting_value FROM setting_dated sd
    WHERE sd.sheet_id = pv.sheet_id AND sd.setting_key = pv.setting_key
      AND sd.from_date = COALESCE(pv.from_date, DATE '0001-01-01'));
