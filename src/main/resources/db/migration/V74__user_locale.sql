-- Each signed-in user's locale: how figures are shown on that user's screen ('en' or 'de').
-- A user with no row has the default, 'en'. Kept per user, across every sheet.
CREATE TABLE user_locale (
    user_name VARCHAR(255) PRIMARY KEY,
    locale VARCHAR(8) NOT NULL
);
