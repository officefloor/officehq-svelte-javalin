-- Settings that carry a figure are dated: each save records its value from a from-date (a save from a
-- from-date already recorded replaces that value). The value in force on a date is the one with the
-- latest from-date on or before it; before every from-date the sheet's starting value applies (the
-- sheet's own columns: due_floor, late_pct, terms, due_cap, clerk_limit, and grade_terms). A blank value
-- means none (no cap, no clerk limit, a grade using the sheet's terms).
CREATE TABLE setting_value (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE         NOT NULL,
    setting     VARCHAR(40)  NOT NULL,
    PRIMARY KEY (sheet_id, setting_key, from_date)
);
