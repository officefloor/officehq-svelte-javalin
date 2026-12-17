-- Policy versions: the policy settings (rounding, floor, cap, terms, late percent and clerk limit)
-- are versioned together. Every change to one of them is a new version of the sheet's policy,
-- numbered from 1 in the order made, from the from-date the change was recorded from (NULL: no
-- from-date, so the version counts on every date). A claim's policy version is the number of
-- versions whose from-date is on or before its date.
CREATE TABLE policy_version (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version     INT          NOT NULL,
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE,
    PRIMARY KEY (sheet_id, version)
);

-- The policy values already recorded become the first versions, in from-date order; those in force
-- from the beginning of time have no from-date.
INSERT INTO policy_version (sheet_id, version, setting_key, from_date)
    SELECT sheet_id,
           ROW_NUMBER() OVER (PARTITION BY sheet_id ORDER BY from_date, setting_key),
           setting_key,
           CASE WHEN from_date = DATE '0001-01-01' THEN NULL ELSE from_date END
    FROM setting_dated
    WHERE setting_key IN ('rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit');
