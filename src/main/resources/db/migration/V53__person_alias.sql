-- A person's aliases: stored trimmed; alias_key is the comparison form, as for names. An alias is
-- unique on its sheet and must not equal any person's name there (checked by the server).
CREATE TABLE person_alias (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT       NOT NULL REFERENCES person (id),
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    alias     VARCHAR(500) NOT NULL,
    alias_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(alias))
);
CREATE UNIQUE INDEX person_alias_sheet_key ON person_alias (sheet_id, alias_key);
CREATE INDEX person_alias_person ON person_alias (person_id);
