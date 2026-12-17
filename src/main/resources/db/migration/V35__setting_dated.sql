-- Settings that carry a figure are dated: the floor, the late percent, the terms (the sheet's,
-- setting_key 'terms', and each grade's, 'terms-A' etc.), the clerk limit and the cap. Each save
-- records a value from a from-date, keeping the values already recorded; a save with a from-date
-- already recorded replaces that value. The value in force on a date is the one with the latest
-- from-date on or before it; before every from-date, the sheet's starting value (floor 1.00, late
-- percent 0.00, terms 14; none for the clerk limit, the cap and a grade's terms). value is the
-- figure as text (two decimals for money and percents, whole days for terms), or NULL for blank:
-- no clerk limit, no cap, or a grade using the sheet's terms.
CREATE TABLE setting_value (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40),
    PRIMARY KEY (sheet_id, setting_key, from_date)
);
-- The values already set apply from the beginning of time.
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'floor', DATE '0001-01-01', CAST(due_floor AS VARCHAR) FROM sheet WHERE due_floor <> 1.00;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'late-pct', DATE '0001-01-01', CAST(late_pct AS VARCHAR) FROM sheet WHERE late_pct <> 0.00;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'terms', DATE '0001-01-01', CAST(terms AS VARCHAR) FROM sheet WHERE terms <> 14;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'clerk-limit', DATE '0001-01-01', CAST(clerk_limit AS VARCHAR) FROM sheet WHERE clerk_limit IS NOT NULL;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'cap', DATE '0001-01-01', CAST(due_cap AS VARCHAR) FROM sheet WHERE due_cap IS NOT NULL;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT sheet_id, 'terms-' || grade, DATE '0001-01-01', CAST(terms AS VARCHAR) FROM grade_terms;
-- The undated columns and the grade terms table are replaced by setting_value.
ALTER TABLE sheet DROP COLUMN due_floor;
ALTER TABLE sheet DROP COLUMN late_pct;
ALTER TABLE sheet DROP COLUMN terms;
ALTER TABLE sheet DROP COLUMN clerk_limit;
ALTER TABLE sheet DROP COLUMN due_cap;
DROP TABLE grade_terms;
