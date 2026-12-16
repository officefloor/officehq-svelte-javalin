-- Each user's chosen locale for how figures are shown on their screen: 'en' or 'de'. A user with
-- no row has 'en'. Kept per user, across every sheet.
CREATE TABLE user_locale (
    user_name VARCHAR(200) PRIMARY KEY,
    locale VARCHAR(8) NOT NULL
);
