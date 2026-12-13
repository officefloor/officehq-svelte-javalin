-- Roles on a sheet: a user name is a clerk unless a row here says otherwise. role is clerk or
-- steward; setting a user's role again replaces it.
CREATE TABLE sheet_role (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role      VARCHAR(10)  NOT NULL CHECK (role IN ('clerk', 'steward')),
    PRIMARY KEY (sheet_id, user_name)
);
-- The sheet's clerk limit: a clerk may settle a claim only when its due is at or below it (a due
-- of n/a is within any limit). Null: no limit. Stewards settle anything.
ALTER TABLE sheet ADD COLUMN clerk_limit DECIMAL(14, 2);
