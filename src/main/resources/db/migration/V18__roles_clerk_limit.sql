-- The sheet's clerk limit (two decimals; NULL: no limit). A clerk can settle a claim only when its
-- due is at or below it; a claim whose due is n/a is within any limit. Stewards settle anything.
ALTER TABLE sheet ADD COLUMN clerk_limit DECIMAL(14, 2);
-- The roles assigned on a sheet, one per user name: CLERK or STEWARD. A name with no row is a clerk.
CREATE TABLE sheet_role (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role      VARCHAR(10)  NOT NULL CHECK (role IN ('clerk', 'steward')),
    PRIMARY KEY (sheet_id, user_name)
);
