-- The locale each signed-in user has chosen on a sheet: how the screen shows figures to them
-- ('en' or 'de'). A user with no row has 'en'. It is the user's own: no audit line, and the as-of
-- view leaves it alone (no undo trigger).
CREATE TABLE user_locale (
    sheet_id VARCHAR(200) NOT NULL,
    user_name VARCHAR(200) NOT NULL,
    locale VARCHAR(10) NOT NULL,
    PRIMARY KEY (sheet_id, user_name)
);
