-- A person's aliases: other names they are known by on the sheet. An alias is stored trimmed and
-- compared as names are (alias_key: case-folded); no alias equals another alias, or any person's
-- name, on its sheet (the latter checked when an alias, a name or a rename is saved).
CREATE TABLE person_alias (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    alias     VARCHAR(500) NOT NULL,
    alias_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(alias)),
    CONSTRAINT person_alias_unique UNIQUE (sheet_id, alias_key)
);
CREATE INDEX person_alias_person ON person_alias (sheet_id, person_id);
