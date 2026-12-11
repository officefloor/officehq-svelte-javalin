-- A person's aliases: other names they go by. An alias is stored without surrounding spaces and,
-- like a name, compared without regard to case; no alias equals another alias on the sheet (nor,
-- as the app checks, any person's name).
CREATE TABLE person_alias (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    alias     VARCHAR(200) NOT NULL,
    alias_key VARCHAR(200) GENERATED ALWAYS AS (LOWER(alias)),
    CONSTRAINT person_alias_unique UNIQUE (sheet_id, alias_key)
);
CREATE INDEX person_alias_person ON person_alias (person_id, id);
CREATE TRIGGER person_alias_history AFTER INSERT, UPDATE, DELETE ON person_alias FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
