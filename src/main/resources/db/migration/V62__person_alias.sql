-- A person's aliases: other names they go by, stored without surrounding spaces. An alias shares the
-- names' uniqueness on the sheet (compared without regard to case, as names are): no alias equals
-- another alias (enforced on alias_key) nor any person's name (checked by the app, both ways).
CREATE TABLE person_alias (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    alias     VARCHAR(200) NOT NULL,
    alias_key VARCHAR(200) GENERATED ALWAYS AS (LOWER(alias)),
    CONSTRAINT person_alias_unique UNIQUE (sheet_id, alias_key)
);
CREATE INDEX person_alias_person ON person_alias (person_id);
CREATE TRIGGER person_alias_undo AFTER INSERT, UPDATE, DELETE ON person_alias FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
