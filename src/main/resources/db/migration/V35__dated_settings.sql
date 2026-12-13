-- Dated settings: each setting that carries a figure (floor, late-pct, terms, terms-A/B/C,
-- clerk-limit, cap) holds a value from each from-date recorded. The value in force on a date is
-- the one with the latest from-date on or before it; before every from-date the sheet's starting
-- value applies (floor 1.00, late-pct 0.00, terms 14; none for the others). A null value is a
-- blank (no clerk limit, no cap, a grade using the sheet's terms). Saving a from-date already
-- recorded replaces its value.
CREATE TABLE setting_value (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40),
    PRIMARY KEY (sheet_id, setting_key, from_date)
);
-- the values set so far hold from the start
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'floor', DATE '0001-01-01', CAST(floor AS VARCHAR) FROM sheet WHERE floor <> 1.00;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'late-pct', DATE '0001-01-01', CAST(late_pct AS VARCHAR) FROM sheet WHERE late_pct <> 0.00;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'terms', DATE '0001-01-01', CAST(terms AS VARCHAR) FROM sheet WHERE terms <> 14;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'clerk-limit', DATE '0001-01-01', CAST(clerk_limit AS VARCHAR) FROM sheet WHERE clerk_limit IS NOT NULL;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'cap', DATE '0001-01-01', CAST(cap AS VARCHAR) FROM sheet WHERE cap IS NOT NULL;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT sheet_id, 'terms-' || grade, DATE '0001-01-01', CAST(terms AS VARCHAR) FROM grade_terms;
ALTER TABLE sheet DROP COLUMN floor;
ALTER TABLE sheet DROP COLUMN late_pct;
ALTER TABLE sheet DROP COLUMN terms;
ALTER TABLE sheet DROP COLUMN clerk_limit;
ALTER TABLE sheet DROP COLUMN cap;
DROP TABLE grade_terms;
