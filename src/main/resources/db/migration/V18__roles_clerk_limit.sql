-- Roles of a sheet: a user name and the role it has there, clerk or steward. A name with no row
-- is a clerk.
CREATE TABLE sheet_role (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role      VARCHAR(20)  NOT NULL,
    CHECK (role IN ('clerk', 'steward')),
    PRIMARY KEY (sheet_id, user_name)
);
-- The clerk limit: a clerk can settle only a claim whose due is at or below it. NULL: no limit.
ALTER TABLE sheet ADD COLUMN clerk_limit DECIMAL(14, 2);
