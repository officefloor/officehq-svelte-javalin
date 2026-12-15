-- The value each policy version set its key to (NULL: blank), as saved.
ALTER TABLE policy_version ADD COLUMN setting_value VARCHAR(2000);

-- The versions already recorded take the value stored for their key and from-date.
UPDATE policy_version p SET setting_value = (
    SELECT d.setting_value FROM sheet_setting_dated d
    WHERE d.sheet_id = p.sheet_id AND d.setting_key = p.setting_key
      AND d.from_date = COALESCE(p.from_date, DATE '0001-01-01'));
