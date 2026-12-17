-- Each user's locale: how the screen shows them figures ('en' or 'de'). A user with no row is 'en'.
CREATE TABLE user_locale (
    user_name VARCHAR(255) PRIMARY KEY,
    locale    VARCHAR(8) NOT NULL
);
