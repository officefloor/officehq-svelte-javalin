-- A person's aliases: other names they are found by. An alias is stored trimmed and shares the
-- names' uniqueness on the sheet (without regard to case), checked against person names in code.
CREATE TABLE person_alias (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL REFERENCES person (id),
    alias     VARCHAR(500) NOT NULL,
    alias_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(TRIM(alias))),
    CONSTRAINT person_alias_once UNIQUE (sheet_id, alias_key)
);
