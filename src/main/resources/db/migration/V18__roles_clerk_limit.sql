-- The sheet's clerk limit: a clerk can settle a claim only when its due is at or below it. NULL
-- means no limit. A claim whose due is n/a is within any limit.
ALTER TABLE sheet ADD COLUMN clerk_limit DECIMAL(19, 2);
-- The role assigned to a user name on a sheet: clerk or steward. A name with no row is a clerk.
-- Stewards settle any claim, whatever the clerk limit.
CREATE TABLE sheet_role (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(255) NOT NULL,
    role      VARCHAR(20)  NOT NULL CHECK (role IN ('clerk', 'steward')),
    PRIMARY KEY (sheet_id, user_name)
);
