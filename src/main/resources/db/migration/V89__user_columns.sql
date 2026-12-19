-- The people-list columns a user has switched off, saved per user (not per sheet): a
-- comma-separated list of column keys. A user with no row sees every column.
CREATE TABLE user_columns (
    user_name VARCHAR(255) PRIMARY KEY,
    hidden VARCHAR(1024) NOT NULL
);
