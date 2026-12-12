-- Each signed-in user's locale (how figures are shown to them): en unless chosen. Per user, not
-- per sheet.
CREATE TABLE user_locale (
    user_name VARCHAR(255) PRIMARY KEY,
    locale VARCHAR(8) NOT NULL
);
