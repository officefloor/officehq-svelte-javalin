-- Each user's locale: how figures are shown to them on screen ('en' when they have none saved).
CREATE TABLE user_locale (
    user_name VARCHAR(255) PRIMARY KEY,
    locale VARCHAR(8) NOT NULL
);
