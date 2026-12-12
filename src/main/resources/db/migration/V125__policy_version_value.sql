-- A policy version keeps the value its change set, so the policy viewer can show it.
ALTER TABLE policy_version ADD COLUMN setting_value VARCHAR(200) NOT NULL DEFAULT '';

UPDATE policy_version v SET setting_value = COALESCE((SELECT d.setting_value FROM setting_dated d
    WHERE d.sheet_id = v.sheet_id AND d.setting_key = v.setting_key AND d.from_date = v.from_date), '');
