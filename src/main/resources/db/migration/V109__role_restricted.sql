-- A fourth role, restricted: one whose people list shows only the people of the crews they lead or
-- belong to (by a person with the user's name) and that person. The role check is widened by
-- rebuilding the table (its check constraint is unnamed).
CREATE TABLE sheet_role_new (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role      VARCHAR(10)  NOT NULL CHECK (role IN ('clerk', 'steward', 'viewer', 'restricted')),
    PRIMARY KEY (sheet_id, user_name)
);
INSERT INTO sheet_role_new (sheet_id, user_name, role) SELECT sheet_id, user_name, role FROM sheet_role;
DROP TABLE sheet_role;
ALTER TABLE sheet_role_new RENAME TO sheet_role;
