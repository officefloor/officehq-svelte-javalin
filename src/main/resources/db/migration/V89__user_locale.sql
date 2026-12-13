-- The locale each user name sees the screen in (en unless chosen); kept per user, across sheets.
CREATE TABLE user_locale (
    user_name VARCHAR(200) PRIMARY KEY,
    locale    VARCHAR(10) NOT NULL
);
