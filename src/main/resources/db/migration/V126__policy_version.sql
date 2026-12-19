-- The policy settings (rounding, floor, cap, terms, late-pct, clerk-limit) are versioned together:
-- every save of one of them is a new policy version of the sheet, numbered from 1 in the order made.
-- A version's from-date is the from-date its value was recorded from (null: it counts always); a
-- claim's version is the number of versions whose from-date is on or before the claim's date.
CREATE TABLE policy_version (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version_no INT NOT NULL,
    setting_key VARCHAR(40) NOT NULL,
    from_date DATE,
    PRIMARY KEY (sheet_id, version_no)
);
-- The policy values saved so far carry over, one version each, in from-date order.
INSERT INTO policy_version (sheet_id, version_no, setting_key, from_date)
SELECT sheet_id, ROW_NUMBER() OVER (PARTITION BY sheet_id ORDER BY from_date, setting_key), setting_key, from_date
FROM sheet_setting WHERE setting_key IN ('rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit');
