-- A sheet's clerk limit: the highest due a clerk may settle (two decimals); NULL means no limit.
ALTER TABLE sheet ADD COLUMN clerk_limit DECIMAL(12, 2);

-- The role a user name has on a sheet. A name with no row is a clerk.
CREATE TABLE sheet_role (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role VARCHAR(20) NOT NULL CHECK (role IN ('clerk', 'steward')),
    PRIMARY KEY (sheet_id, user_name)
);
