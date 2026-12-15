-- Each signed-in user's locale, kept per user (not per sheet): how the screen shows them figures.
-- A user with no row here has the default locale, en.
CREATE TABLE user_locale (
    name VARCHAR(200) PRIMARY KEY,
    locale VARCHAR(10) NOT NULL
);
