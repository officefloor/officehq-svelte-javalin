-- Dated settings: a setting that carries a figure (the floor, the late percent, the sheet's and
-- each grade's terms, the clerk limit, the cap) is recorded from a from-date. The value in force
-- on a date is the one with the latest from-date on or before it; before every from-date the
-- sheet's starting value (floor 1.00, late percent 0.00, terms 14; none for the others). A NULL
-- value is a blank one: no clerk limit, no cap, or a grade using the sheet's terms.
CREATE TABLE setting_dated (
    sheet_id      VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key   VARCHAR(40)  NOT NULL,
    from_date     DATE         NOT NULL,
    setting_value VARCHAR(40),
    PRIMARY KEY (sheet_id, setting_key, from_date)
);

-- The values already set were in force from the beginning of time.
INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)
    SELECT id, 'floor', DATE '0001-01-01', CAST(floor AS VARCHAR) FROM sheet WHERE floor <> 1.00;
INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)
    SELECT id, 'late-pct', DATE '0001-01-01', CAST(late_pct AS VARCHAR) FROM sheet WHERE late_pct <> 0.00;
INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)
    SELECT id, 'terms', DATE '0001-01-01', CAST(terms AS VARCHAR) FROM sheet WHERE terms <> 14;
INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)
    SELECT id, 'clerk-limit', DATE '0001-01-01', CAST(clerk_limit AS VARCHAR) FROM sheet WHERE clerk_limit IS NOT NULL;
INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)
    SELECT id, 'cap', DATE '0001-01-01', CAST(cap AS VARCHAR) FROM sheet WHERE cap IS NOT NULL;
INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)
    SELECT sheet_id, 'terms-' || grade, DATE '0001-01-01', CAST(terms AS VARCHAR) FROM sheet_grade_terms;
