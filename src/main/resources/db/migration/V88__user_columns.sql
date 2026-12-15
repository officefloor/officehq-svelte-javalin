-- The people-list columns each signed-in user has switched off, kept per user (not per sheet):
-- one row per hidden column. A user with no rows here sees every column.
CREATE TABLE user_hidden_column (
    name VARCHAR(200) NOT NULL,
    col VARCHAR(40) NOT NULL,
    PRIMARY KEY (name, col)
);
