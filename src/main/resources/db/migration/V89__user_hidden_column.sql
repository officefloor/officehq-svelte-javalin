-- The people-list columns each signed-in user has switched off on their screen: one row per hidden
-- column; a column with no row is shown. Per user, not per sheet.
CREATE TABLE user_hidden_column (
    user_name VARCHAR(255) NOT NULL,
    column_key VARCHAR(64) NOT NULL,
    PRIMARY KEY (user_name, column_key)
);
