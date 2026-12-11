-- Each user's locale: how figures are shown on that user's screen ('en' unless one is saved).
CREATE TABLE user_locale (
    user_name VARCHAR(200) PRIMARY KEY,
    locale    VARCHAR(10)  NOT NULL
);
