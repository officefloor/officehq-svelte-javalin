-- The sheet's clerk limit: the highest due a clerk may settle (two decimals). NULL means no limit.
ALTER TABLE sheet ADD COLUMN clerk_limit DECIMAL(14, 2);
-- Roles on a sheet, by user name: clerk (the default for any name not listed) or steward. A steward
-- settles any claim; a clerk only one whose due is at or below the clerk limit (a claim with no due,
-- n/a, is within any limit).
CREATE TABLE sheet_role (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role      VARCHAR(20)  NOT NULL,
    CHECK (role IN ('clerk', 'steward')),
    PRIMARY KEY (sheet_id, user_name)
);
