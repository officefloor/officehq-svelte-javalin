-- A person's aliases: other names they go by, stored with surrounding spaces removed. Aliases share
-- the names' uniqueness on a sheet (compared without regard to case): no alias equals another alias
-- (the unique key below) or any person's name (checked by the app, as is a new name or renaming
-- against the aliases).
CREATE TABLE person_alias (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    alias     VARCHAR(500) NOT NULL,
    alias_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(alias))
);
CREATE UNIQUE INDEX person_alias_sheet_key ON person_alias (sheet_id, alias_key);
