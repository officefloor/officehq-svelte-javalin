-- A dated setting's values, each in force from its from-date: clerk-limit, floor, terms, terms-A,
-- terms-B, terms-C, late-pct and cap. The value in force on a date is the one with the latest
-- from-date on or before it; before every from-date the key has its starting value (floor 1.00,
-- late-pct 0.00, terms 14; the others none). A NULL value is blank (no limit, no cap, the sheet's
-- terms). The undated settings (policy-date, period-numbering-from) stay in sheet_setting.
CREATE TABLE sheet_setting_dated (
    sheet_id      VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key   VARCHAR(50)  NOT NULL,
    from_date     DATE         NOT NULL,
    setting_value VARCHAR(200),
    PRIMARY KEY (sheet_id, setting_key, from_date)
);

-- A value set before settings were dated has been in force from the start.
INSERT INTO sheet_setting_dated (sheet_id, setting_key, from_date, setting_value)
SELECT sheet_id, setting_key, DATE '0001-01-01', setting_value FROM sheet_setting
WHERE setting_key IN ('clerk-limit', 'floor', 'terms', 'terms-A', 'terms-B', 'terms-C', 'late-pct', 'cap');

DELETE FROM sheet_setting
WHERE setting_key IN ('clerk-limit', 'floor', 'terms', 'terms-A', 'terms-B', 'terms-C', 'late-pct', 'cap');
