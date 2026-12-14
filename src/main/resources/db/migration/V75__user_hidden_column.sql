-- The people-list columns each signed-in user has switched off on their screen, per sheet.
-- A column with no row is shown. Only that user's screen is affected.
CREATE TABLE user_hidden_column (
    sheet_id VARCHAR(255) NOT NULL,
    user_name VARCHAR(255) NOT NULL,
    column_key VARCHAR(64) NOT NULL,
    PRIMARY KEY (sheet_id, user_name, column_key)
);
