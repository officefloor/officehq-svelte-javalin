-- Settings that carry a figure are dated: each record holds a setting's value in force from its
-- from-date until the key's next from-date. One record per sheet, key and from-date (a save with a
-- from-date already recorded replaces it). value is '' for a blank (no limit, no cap, a grade's terms
-- following the sheet's). Before every from-date a key takes its starting value: the sheet's own
-- column (floor_due, late_pct, terms_days, clerk_limit, cap) or the grade_terms record, which are no
-- longer changed.
CREATE TABLE setting_dated (
    sheet_id      VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key   VARCHAR(100) NOT NULL,
    from_date     DATE         NOT NULL,
    setting_value VARCHAR(50)  NOT NULL,
    PRIMARY KEY (sheet_id, setting_key, from_date)
);
