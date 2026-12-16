-- The people-list columns each user has switched off on their own screen, per sheet. A column
-- with no row here is shown. Only what that user's screen shows changes; it writes no audit line.
CREATE TABLE user_column_hidden (
    user_name VARCHAR(200) NOT NULL,
    sheet_id  VARCHAR(200) NOT NULL,
    col       VARCHAR(40)  NOT NULL,
    PRIMARY KEY (user_name, sheet_id, col)
);
