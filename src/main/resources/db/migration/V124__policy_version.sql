-- The policy settings (the rounding mode, the floor, the cap, the terms, the late percent and the
-- clerk limit) are versioned together: every change to one of them is a new version, numbered from 1
-- per sheet in the order made, with the setting it changed and the from-date it took (NULL: none, a
-- version that is in force on every date). A claim shows the number of versions in force on its date.
CREATE TABLE policy_version (
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    version_no   INT          NOT NULL,
    setting_key  VARCHAR(100) NOT NULL,
    from_date    DATE         NULL,
    PRIMARY KEY (sheet_id, version_no)
);
