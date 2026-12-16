-- Settings that carry a figure are dated: each save records its value from a from-date (the
-- sheet's today when none is given); a save with a from-date already recorded replaces that value.
-- Keys: floor, late-pct, terms, terms-A/B/C (a grade's own terms), clerk-limit, cap. A NULL value is
-- "none" (no clerk limit, no cap, a grade using the sheet's terms). The value in force on a date is
-- the one with the latest from-date on or before it; before every from-date the floor, late percent
-- and terms take the sheet's starting value (1.00, 0.00, 14) and the other keys have none.
CREATE TABLE setting_value (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40),
    PRIMARY KEY (sheet_id, setting_key, from_date)
);
-- The values already saved hold from the start of time.
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'floor', DATE '0001-01-01', CAST(due_floor AS VARCHAR) FROM sheet WHERE due_floor <> 1.00;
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
DROP TABLE grade_terms;
ALTER TABLE sheet DROP COLUMN due_floor;
ALTER TABLE sheet DROP COLUMN late_pct;
ALTER TABLE sheet DROP COLUMN terms;
ALTER TABLE sheet DROP COLUMN clerk_limit;
ALTER TABLE sheet DROP COLUMN cap;
