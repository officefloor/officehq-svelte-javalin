-- Policy versions: the policy settings (the rounding mode, the floor, the cap, the terms, the late
-- percent and the clerk limit) are versioned together. Every change to one of them is a new version
-- of the sheet's policy, numbered from 1 in the order made, recording which setting it changed and
-- the from-date it was recorded from (null: a version that counts always). The version in force on a
-- date is the number of versions whose from-date is on or before it, or that have none.
CREATE TABLE policy_version (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version     INT          NOT NULL,
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE,
    PRIMARY KEY (sheet_id, version)
);

-- The policy values already recorded are its first versions, oldest from-date first.
INSERT INTO policy_version (sheet_id, version, setting_key, from_date)
    SELECT sheet_id, ROW_NUMBER() OVER (PARTITION BY sheet_id ORDER BY from_date, setting_key), setting_key, from_date
    FROM setting_value
    WHERE setting_key IN ('rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit');
