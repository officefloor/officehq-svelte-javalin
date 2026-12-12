-- A person's aliases. An alias shares the names' uniqueness on the sheet: alias_key (the alias
-- trimmed and lower-cased, as names are compared) equals no other alias's and no person's name_key.
CREATE TABLE person_alias (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    alias     VARCHAR(500) NOT NULL,
    alias_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(TRIM(alias)))
);
CREATE UNIQUE INDEX person_alias_key ON person_alias (sheet_id, alias_key);
