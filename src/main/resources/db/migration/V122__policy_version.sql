-- The policy settings (rounding, floor, cap, terms, late-pct, clerk-limit) are versioned together:
-- every save of one of them is a new policy version of the sheet, numbered from 1 in the order made.
-- A version's from-date is that of the value it saved (NULL: none, it counts always). The version in
-- force on a date is the number of versions whose from-date is on or before it, or that have none.
CREATE TABLE policy_version (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version     INT          NOT NULL,
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE,
    PRIMARY KEY (sheet_id, version)
);
-- The values already saved are the first versions, by from-date; those from the start of time have none.
INSERT INTO policy_version (sheet_id, version, setting_key, from_date)
    SELECT sheet_id,
           ROW_NUMBER() OVER (PARTITION BY sheet_id ORDER BY from_date, setting_key),
           setting_key,
           CASEWHEN(from_date = DATE '0001-01-01', CAST(NULL AS DATE), from_date)
    FROM setting_value
    WHERE setting_key IN ('rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit');
