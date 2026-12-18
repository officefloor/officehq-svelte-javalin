-- The policy settings (the rounding mode, the floor, the cap, the terms, the late percent and the
-- clerk limit) are versioned together: every save of one of them is a new policy version, numbered
-- per sheet from 1 in the order made. A version's from_date is the from-date its value was recorded
-- from (the sheet's today for an undated save), or NULL for none: such a version counts always.
-- The version in force on a date is the number of versions whose from-date is on or before it.
CREATE TABLE policy_version (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version     INT          NOT NULL,
    setting_key VARCHAR(40)  NOT NULL,
    from_date   DATE,
    setting     VARCHAR(40),
    UNIQUE (sheet_id, version)
);
-- The values already recorded are the first versions, in from-date order; those from the beginning
-- of time have no from-date.
INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting)
    SELECT sheet_id,
           ROW_NUMBER() OVER (PARTITION BY sheet_id ORDER BY from_date, setting_key),
           setting_key,
           CASE WHEN from_date = DATE '0001-01-01' THEN NULL ELSE from_date END,
           setting
    FROM setting_value
    WHERE setting_key IN ('rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit');
CREATE TRIGGER policy_version_undo AFTER INSERT, UPDATE, DELETE ON policy_version FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
