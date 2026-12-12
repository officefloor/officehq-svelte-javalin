-- Dated settings: a setting that carries a figure (the clerk limit, the floor, the cap, the terms,
-- the terms of each grade, the late percent) is recorded with a from-date. The value in force on a
-- date is the one with the latest from-date on or before it; before every from-date the sheet's
-- starting value applies (floor 1.00, late percent 0.00, terms 14; none for the others). A null value
-- is a value cleared: no clerk limit, no cap, a grade on the sheet's terms, the starting value.
-- Keys: clerk-limit, floor, cap, terms, terms-A, terms-B, terms-C, late-pct.
CREATE TABLE setting_value (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40),
    PRIMARY KEY (sheet_id, setting_key, from_date)
);

-- Values already set on a sheet are kept, from its today (the real date when none is set).
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'clerk-limit', COALESCE(today, CURRENT_DATE), CAST(clerk_limit AS VARCHAR) FROM sheet WHERE clerk_limit IS NOT NULL;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'cap', COALESCE(today, CURRENT_DATE), CAST(cap AS VARCHAR) FROM sheet WHERE cap IS NOT NULL;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'floor', COALESCE(today, CURRENT_DATE), CAST(floor AS VARCHAR) FROM sheet WHERE floor <> 1.00;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'late-pct', COALESCE(today, CURRENT_DATE), CAST(late_pct AS VARCHAR) FROM sheet WHERE late_pct <> 0.00;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT id, 'terms', COALESCE(today, CURRENT_DATE), CAST(terms AS VARCHAR) FROM sheet WHERE terms <> 14;
INSERT INTO setting_value (sheet_id, setting_key, from_date, setting)
    SELECT g.sheet_id, 'terms-' || TRIM(g.grade), COALESCE(s.today, CURRENT_DATE), CAST(g.terms AS VARCHAR)
    FROM grade_terms g JOIN sheet s ON s.id = g.sheet_id;

ALTER TABLE sheet DROP COLUMN clerk_limit;
ALTER TABLE sheet DROP COLUMN cap;
ALTER TABLE sheet DROP COLUMN floor;
ALTER TABLE sheet DROP COLUMN late_pct;
ALTER TABLE sheet DROP COLUMN terms;
DROP TABLE grade_terms;
