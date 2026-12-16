-- A policy version keeps the value it saved (NULL: none), so the versions can be listed as made.
ALTER TABLE policy_version ADD COLUMN setting VARCHAR(40);
-- The versions already made take the value saved for their key and from-date.
UPDATE policy_version pv SET setting = (
    SELECT sv.setting FROM setting_value sv
    WHERE sv.sheet_id = pv.sheet_id AND sv.setting_key = pv.setting_key
      AND sv.from_date = COALESCE(pv.from_date, DATE '0001-01-01'));
