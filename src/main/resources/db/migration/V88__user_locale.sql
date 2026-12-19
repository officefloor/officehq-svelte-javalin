-- A user's locale, saved per user (not per sheet): how the screen shows that user's figures.
-- A user with no row has the default, en.
CREATE TABLE user_pref (
    user_name VARCHAR(255) PRIMARY KEY,
    locale VARCHAR(8) NOT NULL
);
