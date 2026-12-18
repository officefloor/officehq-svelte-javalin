-- Settings that carry a figure are dated: each row is a setting's value from a date on, until the
-- setting's next later from-date. Keys: clerk-limit, floor, terms, terms-A, terms-B, terms-C,
-- late-pct, cap (and any later limit or threshold). The value is as saved: two decimals for an
-- amount or percent, whole days for terms; blank ('') for none (no clerk limit, no cap, or a grade
-- that uses the sheet's terms). One value per key per from-date: a save on the same from-date
-- replaces it. Before a key's first from-date a claim takes the sheet's starting value (floor 1.00,
-- late percent 0.00, terms 14 days; a grade the sheet's terms; no clerk limit, no cap).
CREATE TABLE sheet_setting (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40) NOT NULL,
    from_date DATE NOT NULL,
    setting_value VARCHAR(40) NOT NULL,
    PRIMARY KEY (sheet_id, setting_key, from_date)
);
-- The settings saved so far carry over, from the sheet's today.
INSERT INTO sheet_setting SELECT id, 'clerk-limit', today, CAST(clerk_limit AS VARCHAR) FROM sheet WHERE clerk_limit IS NOT NULL;
INSERT INTO sheet_setting SELECT id, 'floor', today, CAST(floor AS VARCHAR) FROM sheet WHERE floor <> 1.00;
INSERT INTO sheet_setting SELECT id, 'terms', today, CAST(terms AS VARCHAR) FROM sheet WHERE terms <> 14;
INSERT INTO sheet_setting SELECT id, 'late-pct', today, CAST(late_pct AS VARCHAR) FROM sheet WHERE late_pct <> 0.00;
INSERT INTO sheet_setting SELECT id, 'cap', today, CAST(cap AS VARCHAR) FROM sheet WHERE cap IS NOT NULL;
INSERT INTO sheet_setting SELECT g.sheet_id, 'terms-' || g.grade, s.today, CAST(g.terms AS VARCHAR)
    FROM sheet_grade_terms g JOIN sheet s ON s.id = g.sheet_id;
ALTER TABLE sheet DROP COLUMN clerk_limit;
ALTER TABLE sheet DROP COLUMN floor;
ALTER TABLE sheet DROP COLUMN terms;
ALTER TABLE sheet DROP COLUMN late_pct;
ALTER TABLE sheet DROP COLUMN cap;
DROP TABLE sheet_grade_terms;
