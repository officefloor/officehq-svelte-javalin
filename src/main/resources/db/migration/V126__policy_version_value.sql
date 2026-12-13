-- Each policy version records the value its change set (as the audit shows it: a cleared floor, late
-- percent or terms shows its default, any other cleared setting blank).
ALTER TABLE policy_version ADD COLUMN setting VARCHAR(200);

-- The versions already recorded take the value stored for their setting and from-date.
UPDATE policy_version pv SET setting = (
    SELECT sv.setting FROM setting_value sv
    WHERE sv.sheet_id = pv.sheet_id AND sv.setting_key = pv.setting_key AND sv.from_date = pv.from_date);
