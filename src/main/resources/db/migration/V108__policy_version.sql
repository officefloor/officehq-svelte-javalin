-- The policy settings (rounding, floor, cap, terms, late-pct, clerk-limit) are versioned together:
-- every change to one of them is a new policy version, numbered from 1 per sheet in the order made.
-- from_date is the date the change is in force from; NULL means it counts always.
CREATE TABLE policy_version (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version     INT          NOT NULL,
    setting_key VARCHAR(50)  NOT NULL,
    from_date   DATE,
    PRIMARY KEY (sheet_id, version)
);

-- The policy values already recorded, oldest from-date first (one from the start counts always).
INSERT INTO policy_version (sheet_id, version, setting_key, from_date)
SELECT sheet_id,
       ROW_NUMBER() OVER (PARTITION BY sheet_id ORDER BY from_date, setting_key),
       setting_key,
       CASE WHEN from_date = DATE '0001-01-01' THEN NULL ELSE from_date END
FROM sheet_setting_dated
WHERE setting_key IN ('rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit');
