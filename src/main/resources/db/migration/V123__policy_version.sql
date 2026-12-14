-- The policy settings (rounding, floor, cap, terms, late-pct and clerk-limit) are versioned
-- together: every change to one of them is a new policy version, numbered from 1 in the order made
-- per sheet, recording which setting changed, its value (null: blank) and the from-date it holds
-- from (null: from always). The current version is the highest number; the version in force on a
-- date is the number of versions whose from-date is on or before it (one with none counts always).
CREATE TABLE policy_version (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version     INT          NOT NULL,
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE,
    setting     VARCHAR(40),
    PRIMARY KEY (sheet_id, version)
);
