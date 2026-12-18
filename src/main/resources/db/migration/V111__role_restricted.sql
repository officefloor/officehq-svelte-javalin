-- A fourth role, restricted: lists only the user's own person and the people of the crews that
-- person leads or belongs to; every other figure is still over everyone. The role check is
-- unnamed, so the table is rebuilt with the wider check.
CREATE TABLE sheet_role_new (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL,
    role      VARCHAR(20)  NOT NULL,
    CHECK (role IN ('clerk', 'steward', 'viewer', 'restricted')),
    PRIMARY KEY (sheet_id, user_name)
);
INSERT INTO sheet_role_new (sheet_id, user_name, role) SELECT sheet_id, user_name, role FROM sheet_role;
DROP TABLE sheet_role;
ALTER TABLE sheet_role_new RENAME TO sheet_role;
CREATE TRIGGER sheet_role_undo AFTER INSERT, UPDATE, DELETE ON sheet_role FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
