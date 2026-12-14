-- A sheet's roles: a user name's role on the sheet, clerk or steward. A name without a row is a clerk.
CREATE TABLE sheet_role (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role      VARCHAR(20)  NOT NULL CHECK (role IN ('clerk', 'steward')),
    PRIMARY KEY (sheet_id, user_name)
);

-- A sheet's settings, by key; a key without a row (or with a NULL value) is blank. The values are
-- validated per key by SettingController (clerk-limit: an amount with two decimals).
CREATE TABLE sheet_setting (
    sheet_id      VARCHAR(200) NOT NULL REFERENCES sheet (id),
    setting_key   VARCHAR(50)  NOT NULL,
    setting_value VARCHAR(200),
    PRIMARY KEY (sheet_id, setting_key)
);
