-- The permission matrix gains "today": which roles may change the sheet's today. The table is
-- rebuilt so its action check admits it.
CREATE TABLE sheet_permission_new (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    action   VARCHAR(20)  NOT NULL CHECK (action IN ('open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today')),
    roles    VARCHAR(200) NOT NULL,
    PRIMARY KEY (sheet_id, action)
);
INSERT INTO sheet_permission_new (sheet_id, action, roles) SELECT sheet_id, action, roles FROM sheet_permission;
DROP TABLE sheet_permission;
ALTER TABLE sheet_permission_new RENAME TO sheet_permission;
