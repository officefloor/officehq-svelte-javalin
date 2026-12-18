-- Each merge of a person into another, kept so the steward who made it can undo the last merge into a
-- person on the same sheet-today. rows_data holds, serialized, the merged person's own rows as they were
-- dropped, the claims that came from them with the list order each had, and the aliases that moved;
-- name_alias_id is the alias their name became. An undone merge is marked, and cannot be undone again.
CREATE TABLE person_merge (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id      VARCHAR(200) NOT NULL REFERENCES sheet (id),
    from_id       BIGINT       NOT NULL,
    into_id       BIGINT       NOT NULL,
    merged_by     VARCHAR(200) NOT NULL,
    merged_on     DATE         NOT NULL,
    from_name     VARCHAR(200) NOT NULL,
    name_alias_id BIGINT,
    rows_data     VARBINARY(1000000) NOT NULL,
    undone        BOOLEAN DEFAULT FALSE NOT NULL
);
CREATE INDEX person_merge_into ON person_merge (sheet_id, into_id, id);
