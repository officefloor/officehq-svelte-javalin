-- Each user's choice of people-list columns hidden on that user's screen (none unless saved):
-- the hidden column ids, comma separated.
CREATE TABLE user_columns (
    user_name VARCHAR(200) PRIMARY KEY,
    hidden    VARCHAR(1000) NOT NULL
);
